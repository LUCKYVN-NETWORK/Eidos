package me.stella.eidos.execution.engine;

import me.stella.eidos.execution.contract.SyncDispatcher;
import me.stella.eidos.execution.contract.TaskHandle;
import org.bukkit.Bukkit;
import org.bukkit.plugin.Plugin;
import org.bukkit.scheduler.BukkitTask;

import java.time.Duration;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.TimeUnit;
import java.util.function.LongSupplier;
import java.util.logging.Level;

/**
 * Main-thread dispatcher. Work issued on the main thread runs in place; work from other threads joins one
 * queue that a single Bukkit task drains on the next tick, so N hops cost one scheduler task instead of N.
 * <p>
 * Guarantees:
 * <ul>
 *     <li>Queued work runs on the main thread in the order it was queued.</li>
 *     <li>A drain runs at most the work queued when it started; work arriving meanwhile runs on a later
 *     drain, so a busy producer cannot hold the main thread for the rest of the tick.</li>
 *     <li>Each queued item either runs or is refused, exactly once.</li>
 *     <li>{@link #markShuttingDown()} fails all queued and scheduled work that has not started with
 *     {@link RejectedExecutionException}, so nothing waits on tasks Bukkit cancels at plugin disable.</li>
 * </ul>
 */
public final class BukkitSyncDispatcher implements SyncDispatcher {

    /** The Bukkit calls this dispatcher makes; a seam for offline tests. */
    interface MainThreadHost {
        boolean isPrimaryThread();

        boolean isEnabled();

        String name();

        BukkitTask runTask(Runnable task);

        BukkitTask runTaskLater(Runnable task, long delayTicks);

        BukkitTask runTaskTimer(Runnable task, long delayTicks, long periodTicks);

        void warn(String message, Throwable failure);
    }

    private static final int PENDING = 0;
    private static final int STARTED = 1;
    private static final int SETTLED = 2;

    private final MainThreadHost host;
    private final ConcurrentLinkedQueue<SyncWork<?>> queue = new ConcurrentLinkedQueue<>();
    /** Items offered and not yet polled; bounds each drain. Incremented before offer, so it never undercounts. */
    private final AtomicInteger queued = new AtomicInteger();
    private final AtomicBoolean drainScheduled = new AtomicBoolean();
    private final Runnable drain = this::drain;
    /** Settles scheduleSync* work that has not started; touched only by scheduleSync* calls. */
    private final Set<Runnable> shutdownSettlers = ConcurrentHashMap.newKeySet();
    private volatile boolean shuttingDown;

    private static final int BACKLOG_ITEMS = 20_000;
    private static final int BACKLOG_DRAINS = 5;
    private static final long BACKLOG_WARN_INTERVAL_NANOS = TimeUnit.MINUTES.toNanos(1);

    private final int backlogItems;
    private final int backlogDrains;
    private final long backlogWarnIntervalNanos;
    private final LongSupplier nanoClock;
    /** Main thread only: consecutive drains that started with more than {@code backlogItems} queued. */
    private int backlogStreak;
    private long lastBacklogWarnNanos;
    private boolean backlogWarned;

    public BukkitSyncDispatcher(Plugin plugin) {
        this(bukkitHost(Objects.requireNonNull(plugin, "plugin cannot be null")));
    }

    BukkitSyncDispatcher(MainThreadHost host) {
        this(host, BACKLOG_ITEMS, BACKLOG_DRAINS, BACKLOG_WARN_INTERVAL_NANOS, System::nanoTime);
    }

    BukkitSyncDispatcher(MainThreadHost host, int backlogItems, int backlogDrains, long backlogWarnIntervalNanos,
                         LongSupplier nanoClock) {
        this.host = Objects.requireNonNull(host, "host cannot be null");
        this.backlogItems = backlogItems;
        this.backlogDrains = backlogDrains;
        this.backlogWarnIntervalNanos = backlogWarnIntervalNanos;
        this.nanoClock = Objects.requireNonNull(nanoClock, "nanoClock cannot be null");
    }

    /**
     * Refuses new work and fails all queued or scheduled work that has not started.
     */
    public void markShuttingDown() {
        shuttingDown = true;
        settleQueued();
        for (Runnable settler : shutdownSettlers.toArray(Runnable[]::new)) {
            shutdownSettlers.remove(settler);
            try {
                settler.run();
            } catch (Throwable t) {
                host.warn("Scheduled SYNC task failed to settle at shutdown", t);
            }
        }
    }

    @Override
    public boolean isMainThread() {
        return host.isPrimaryThread();
    }

    @Override
    public boolean isAvailable() {
        return !shuttingDown && host.isEnabled();
    }

    @Override
    public CompletableFuture<Void> runSync(Runnable task) {
        Objects.requireNonNull(task, "task cannot be null");
        CompletableFuture<Void> output = new CompletableFuture<>();
        if (host.isPrimaryThread()) {
            try {
                task.run();
                output.complete(null);
            } catch (Throwable t) {
                output.completeExceptionally(t);
            }
            return output;
        }
        enqueue(new SyncWork<>(task, output));
        return output;
    }

    @Override
    public <T> CompletableFuture<T> callSync(Callable<T> task) {
        Objects.requireNonNull(task, "task cannot be null");
        CompletableFuture<T> output = new CompletableFuture<>();
        if (host.isPrimaryThread()) {
            try {
                output.complete(task.call());
            } catch (Throwable t) {
                output.completeExceptionally(t);
            }
            return output;
        }
        enqueue(new SyncWork<>(task, output));
        return output;
    }

    // ------------------------------------------------------------------ queue

    private void enqueue(SyncWork<?> work) {
        if (!isAvailable()) {
            work.refuse(unavailableException());
            return;
        }
        queued.incrementAndGet();
        queue.offer(work);
        if (!drainScheduled.get() && drainScheduled.compareAndSet(false, true)) {
            scheduleDrain();
        }
        // Offered after markShuttingDown's sweep: settle it here instead (the poll decides who gets it).
        if (shuttingDown) {
            settleQueued();
        }
    }

    private void scheduleDrain() {
        try {
            host.runTask(drain);
        } catch (Throwable t) {
            // Plugin disabled or scheduler refusing: nothing will drain this queue.
            drainScheduled.set(false);
            settleQueued();
            if (!shuttingDown) {
                host.warn("Failed to schedule the SYNC drain task", t);
            }
        }
    }

    /** Main thread. */
    private void drain() {
        // Reset first: work offered from here on schedules the next drain itself.
        drainScheduled.set(false);
        int limit = queued.get();
        noteBacklog(limit);
        for (int i = 0; i < limit; i++) {
            SyncWork<?> work = queue.poll();
            if (work == null) {
                break;
            }
            queued.decrementAndGet();
            work.run();
        }
        if (!queue.isEmpty() && !shuttingDown && drainScheduled.compareAndSet(false, true)) {
            scheduleDrain();
        }
    }

    /**
     * Main thread, once per drain. Warns, at most once per interval, when {@code backlogDrains} drains in a row
     * each started with more than {@code backlogItems} queued: producers outpace the main thread or its work
     * overruns the tick. Costs one comparison per drain and nothing per task.
     */
    private void noteBacklog(int depth) {
        if (depth <= backlogItems) {
            backlogStreak = 0;
            return;
        }
        if (++backlogStreak < backlogDrains) {
            return;
        }
        long now = nanoClock.getAsLong();
        if (backlogWarned && now - lastBacklogWarnNanos < backlogWarnIntervalNanos) {
            return;
        }
        backlogWarned = true;
        lastBacklogWarnNanos = now;
        host.warn("SYNC queue for " + host.name() + " holds " + depth + " tasks after " + backlogStreak
                + " consecutive ticks; main-thread work is arriving faster than it drains", null);
    }

    private void settleQueued() {
        RejectedExecutionException reason = null;
        SyncWork<?> work;
        while ((work = queue.poll()) != null) {
            queued.decrementAndGet();
            if (reason == null) {
                reason = notRunException();
            }
            work.refuse(reason);
        }
    }

    /** A queued hop: runs once on the main thread or is refused. */
    private static final class SyncWork<T> implements Runnable {

        private final Object task;
        private final CompletableFuture<T> output;

        SyncWork(Runnable task, CompletableFuture<T> output) {
            this.task = task;
            this.output = output;
        }

        SyncWork(Callable<T> task, CompletableFuture<T> output) {
            this.task = task;
            this.output = output;
        }

        @Override
        @SuppressWarnings("unchecked")
        public void run() {
            try {
                if (task instanceof Callable<?> callable) {
                    output.complete((T) callable.call());
                } else {
                    ((Runnable) task).run();
                    output.complete(null);
                }
            } catch (Throwable t) {
                output.completeExceptionally(t);
            }
        }

        void refuse(Throwable reason) {
            output.completeExceptionally(reason);
        }
    }

    // ------------------------------------------------------------------ scheduled work

    @Override
    public TaskHandle<Void> scheduleSync(Duration delay, Runnable task) {
        Objects.requireNonNull(delay, "delay cannot be null");
        Objects.requireNonNull(task, "task cannot be null");
        CompletableFuture<Void> status = new CompletableFuture<>();
        if (!isAvailable()) {
            status.completeExceptionally(unavailableException());
            return TaskHandle.completed(status);
        }
        AtomicInteger state = new AtomicInteger(PENDING);
        AtomicReference<BukkitTask> bukkitTask = new AtomicReference<>();
        Runnable settle = () -> {
            if (state.compareAndSet(PENDING, SETTLED)) {
                cancelQuietly(bukkitTask.get());
                status.completeExceptionally(notRunException());
            }
        };
        shutdownSettlers.add(settle);
        try {
            bukkitTask.set(host.runTaskLater(() -> {
                shutdownSettlers.remove(settle);
                if (!state.compareAndSet(PENDING, STARTED)) {
                    return;
                }
                try {
                    task.run();
                    status.complete(null);
                } catch (Throwable t) {
                    status.completeExceptionally(t);
                }
            }, toTicks(delay, false)));
        } catch (Throwable t) {
            shutdownSettlers.remove(settle);
            if (state.compareAndSet(PENDING, SETTLED)) {
                status.completeExceptionally(t);
            }
            return TaskHandle.completed(status);
        }
        if (shuttingDown) {
            shutdownSettlers.remove(settle);
            settle.run();
        }
        return new TaskHandle<>() {
            @Override
            public boolean cancel(boolean mayInterruptIfRunning) {
                if (!state.compareAndSet(PENDING, SETTLED)) {
                    return false;
                }
                shutdownSettlers.remove(settle);
                cancelQuietly(bukkitTask.get());
                status.cancel(mayInterruptIfRunning);
                return true;
            }

            @Override
            public CompletableFuture<Void> status() {
                return status;
            }
        };
    }

    @Override
    public TaskHandle<Void> scheduleSyncAtFixedRate(Duration initialDelay, Duration period, Runnable task) {
        Objects.requireNonNull(initialDelay, "initialDelay cannot be null");
        Objects.requireNonNull(period, "period cannot be null");
        Objects.requireNonNull(task, "task cannot be null");
        CompletableFuture<Void> status = new CompletableFuture<>();
        if (!isAvailable()) {
            status.completeExceptionally(unavailableException());
            return TaskHandle.completed(status);
        }
        AtomicReference<BukkitTask> bukkitTask = new AtomicReference<>();
        Runnable settle = () -> {
            cancelQuietly(bukkitTask.get());
            status.completeExceptionally(new RejectedExecutionException(
                    "SYNC dispatcher for " + host.name() + " shut down; periodic task stopped"));
        };
        shutdownSettlers.add(settle);
        try {
            bukkitTask.set(host.runTaskTimer(task, toTicks(initialDelay, false), toTicks(period, true)));
        } catch (Throwable t) {
            shutdownSettlers.remove(settle);
            status.completeExceptionally(t);
            return TaskHandle.completed(status);
        }
        if (shuttingDown) {
            shutdownSettlers.remove(settle);
            settle.run();
        }
        AtomicBoolean cancelled = new AtomicBoolean();
        return new TaskHandle<>() {
            @Override
            public boolean cancel(boolean mayInterruptIfRunning) {
                if (!cancelled.compareAndSet(false, true)) {
                    return false;
                }
                shutdownSettlers.remove(settle);
                cancelQuietly(bukkitTask.get());
                status.cancel(mayInterruptIfRunning);
                return true;
            }

            @Override
            public CompletableFuture<Void> status() {
                return status;
            }
        };
    }

    // ------------------------------------------------------------------ helpers

    private static void cancelQuietly(BukkitTask task) {
        if (task != null) {
            try {
                task.cancel();
            } catch (Throwable ignored) {
                // Already cancelled by Bukkit at plugin disable.
            }
        }
    }

    private static long toTicks(Duration duration, boolean minimumOne) {
        long millis = Math.max(0L, duration.toMillis());
        if (millis == 0L) {
            return minimumOne ? 1L : 0L;
        }
        return Math.max(1L, Math.round(millis / 50.0d));
    }

    private RejectedExecutionException notRunException() {
        return new RejectedExecutionException("SYNC dispatcher for " + host.name()
                + " shut down or was disabled before the task ran");
    }

    private IllegalStateException unavailableException() {
        return new IllegalStateException("Cannot dispatch SYNC task while " + host.name() + " is disabled or shutting down");
    }

    private static MainThreadHost bukkitHost(Plugin plugin) {
        return new MainThreadHost() {
            @Override
            public boolean isPrimaryThread() {
                return Bukkit.isPrimaryThread();
            }

            @Override
            public boolean isEnabled() {
                return plugin.isEnabled();
            }

            @Override
            public String name() {
                return plugin.getName();
            }

            @Override
            public BukkitTask runTask(Runnable task) {
                return Bukkit.getScheduler().runTask(plugin, task);
            }

            @Override
            public BukkitTask runTaskLater(Runnable task, long delayTicks) {
                return Bukkit.getScheduler().runTaskLater(plugin, task, delayTicks);
            }

            @Override
            public BukkitTask runTaskTimer(Runnable task, long delayTicks, long periodTicks) {
                return Bukkit.getScheduler().runTaskTimer(plugin, task, delayTicks, periodTicks);
            }

            @Override
            public void warn(String message, Throwable failure) {
                plugin.getLogger().log(Level.WARNING, message, failure);
            }
        };
    }
}
