package me.stella.eidos.execution.engine;

import me.stella.eidos.execution.contract.AbandonableTask;
import me.stella.eidos.execution.contract.EngineExecutor;
import me.stella.eidos.execution.contract.ExecutionContext;
import me.stella.eidos.execution.contract.ExecutionMode;
import me.stella.eidos.execution.contract.SyncDispatcher;
import me.stella.eidos.execution.contract.TaskHandle;
import me.stella.eidos.execution.contract.TaskMetrics;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.Objects;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.Executor;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.FutureTask;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.locks.LockSupport;
import java.util.function.BiConsumer;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * Three-lane execution engine isolating timing triggers, bounded CPU async pools,
 * Java 21 virtual threads, and main-thread Bukkit dispatch.
 */
public final class ResilientExecutionEngine implements EngineExecutor {

    private final Logger logger;
    private final SyncDispatcher syncDispatcher;
    private final ExecutorService asyncExecutor;
    private final ExecutorService virtualExecutor;
    /** VIRTUAL entry point for dispatches: main-thread callers go through the spawner. */
    private final Executor virtualLane = this::dispatchVirtual;
    private final VirtualSpawner spawner = new VirtualSpawner();
    private final ScheduledExecutorService timingExecutor;

    private final AtomicLong lastHeartbeatMillis = new AtomicLong(System.currentTimeMillis());
    private final AtomicInteger executingTasks = new AtomicInteger();
    private final AtomicInteger awaitingTasks = new AtomicInteger();
    private final AtomicInteger loopingTasks = new AtomicInteger();
    /**
     * Settles timer-backed statuses still pending at close. Touched only by schedule* calls, never by
     * submit/execute, so the hot paths pay nothing for it.
     */
    private final Set<Runnable> closeSettlers = ConcurrentHashMap.newKeySet();
    private volatile boolean shuttingDown;
    private volatile boolean closed;
    /** How long {@link #close()} waits for running tasks to finish. */
    private final Duration closeWait;
    /** Platform threads of this engine's pools, so close() can tell it is running on one of them. */
    private final Set<Thread> poolThreads = ConcurrentHashMap.newKeySet();
    /** Name prefix of this engine's virtual threads, unique per engine for the same reason. */
    private final String virtualPrefix;

    /** Default time {@link #close()} waits for running tasks before it returns. */
    public static final Duration DEFAULT_CLOSE_WAIT = Duration.ofSeconds(3);
    private static final AtomicInteger ENGINE_IDS = new AtomicInteger();

    public ResilientExecutionEngine(Logger logger, SyncDispatcher syncDispatcher, int asyncThreadCount) {
        this(logger, syncDispatcher, asyncThreadCount, DEFAULT_CLOSE_WAIT);
    }

    /**
     * @param closeWait how long {@link #close()} waits for tasks still running after their lanes stop. When a
     *                  plugin is unloaded its jar closes as soon as onDisable returns, so code still running
     *                  after that point fails to load classes; waiting here keeps it inside onDisable.
     */
    public ResilientExecutionEngine(Logger logger, SyncDispatcher syncDispatcher, int asyncThreadCount,
                                    Duration closeWait) {
        this.closeWait = Objects.requireNonNull(closeWait, "closeWait cannot be null");
        this.virtualPrefix = "eidos-virtual-" + ENGINE_IDS.incrementAndGet() + "-";
        this.logger = Objects.requireNonNull(logger, "logger cannot be null");
        this.syncDispatcher = Objects.requireNonNull(syncDispatcher, "syncDispatcher cannot be null");
        int safeAsyncThreads = Math.max(2, Math.min(32, asyncThreadCount));
        this.asyncExecutor = Executors.newFixedThreadPool(safeAsyncThreads, namedFactory("eidos-async", poolThreads));
        this.virtualExecutor = Executors.newThreadPerTaskExecutor(
                Thread.ofVirtual().name(virtualPrefix, 0).factory()
        );
        ScheduledThreadPoolExecutor timer = new ScheduledThreadPoolExecutor(
                Math.max(2, Math.min(4, safeAsyncThreads)),
                namedFactory("eidos-timer", poolThreads)
        );
        timer.setRemoveOnCancelPolicy(true);
        this.timingExecutor = timer;
        this.timingExecutor.scheduleAtFixedRate(
                () -> lastHeartbeatMillis.set(System.currentTimeMillis()),
                0L,
                1L,
                TimeUnit.SECONDS
        );
    }

    public static int defaultAsyncThreadCount() {
        int cores = Math.max(1, Runtime.getRuntime().availableProcessors());
        return Math.max(4, Math.min(32, cores * 2));
    }

    @Override
    public boolean isMainThread() {
        return syncDispatcher.isMainThread();
    }

    @Override
    public TaskHandle<Void> submit(ExecutionMode mode, Runnable task) {
        Objects.requireNonNull(mode, "mode cannot be null");
        Objects.requireNonNull(task, "task cannot be null");
        return switch (mode) {
            case SYNC -> TaskHandle.completed(syncDispatcher.runSync(task));
            case ASYNC -> submitToExecutor(asyncExecutor, () -> {
                task.run();
                return null;
            }, "async");
            case VIRTUAL -> {
                ExecutionContext ctx = ExecutionContext.capture("virtual");
                yield submitToExecutor(virtualLane, ctx.wrap(() -> {
                    task.run();
                    return null;
                }), "virtual");
            }
        };
    }

    @Override
    public <T> TaskHandle<T> submit(ExecutionMode mode, Callable<T> task) {
        Objects.requireNonNull(mode, "mode cannot be null");
        Objects.requireNonNull(task, "task cannot be null");
        return switch (mode) {
            case SYNC -> TaskHandle.completed(syncDispatcher.callSync(task));
            case ASYNC -> submitToExecutor(asyncExecutor, task, "async-callable");
            case VIRTUAL -> {
                ExecutionContext ctx = ExecutionContext.capture("virtual-callable");
                yield submitToExecutor(virtualLane, ctx.wrap(task), "virtual-callable");
            }
        };
    }

    @Override
    public void execute(ExecutionMode mode, Runnable task) {
        Objects.requireNonNull(mode, "mode cannot be null");
        Objects.requireNonNull(task, "task cannot be null");
        switch (mode) {
            case SYNC -> executeSync(task);
            case ASYNC -> executeOn(asyncExecutor, task, "async-fire");
            case VIRTUAL -> {
                ExecutionContext ctx = ExecutionContext.capture("virtual-fire");
                executeOn(virtualLane, ctx.wrap(task), "virtual-fire");
            }
        }
    }

    @Override
    public void reportUnhandled(String source, Throwable failure) {
        if (!shuttingDown) {
            logger.log(Level.WARNING, "Unhandled failure in " + source, failure);
        }
    }

    @Override
    public boolean tryExecute(ExecutionMode mode, Runnable task) {
        Objects.requireNonNull(mode, "mode cannot be null");
        Objects.requireNonNull(task, "task cannot be null");
        if (closed || shuttingDown) {
            return false;
        }
        return switch (mode) {
            case SYNC -> executeSync(task);
            case ASYNC -> executeOn(asyncExecutor, task, "async-fire");
            case VIRTUAL -> executeOn(virtualLane, task, "virtual-fire");
        };
    }

    @Override
    public TaskHandle<Void> schedule(ExecutionMode mode, Duration delay, Runnable task) {
        Objects.requireNonNull(mode, "mode cannot be null");
        Objects.requireNonNull(delay, "delay cannot be null");
        Objects.requireNonNull(task, "task cannot be null");
        return switch (mode) {
            case SYNC -> syncDispatcher.scheduleSync(delay, task);
            case ASYNC -> scheduleDelayed(delay, () -> {
                task.run();
                return null;
            }, asyncExecutor, "async-delayed");
            case VIRTUAL -> {
                ExecutionContext ctx = ExecutionContext.capture("virtual-delayed");
                yield scheduleDelayed(delay, ctx.wrap(() -> {
                    task.run();
                    return null;
                }), virtualExecutor, "virtual-delayed");
            }
        };
    }

    @Override
    public <T> TaskHandle<T> schedule(ExecutionMode mode, Duration delay, Callable<T> task) {
        Objects.requireNonNull(mode, "mode cannot be null");
        Objects.requireNonNull(delay, "delay cannot be null");
        Objects.requireNonNull(task, "task cannot be null");
        return switch (mode) {
            case SYNC -> {
                CompletableFuture<T> future = new CompletableFuture<>();
                TaskHandle<Void> handle = syncDispatcher.scheduleSync(delay, () -> {
                    try {
                        future.complete(task.call());
                    } catch (Throwable t) {
                        future.completeExceptionally(t);
                    }
                });
                yield new DelegatingHandle<>(future, handle);
            }
            case ASYNC -> scheduleDelayed(delay, task, asyncExecutor, "async-delayed-callable");
            case VIRTUAL -> {
                ExecutionContext ctx = ExecutionContext.capture("virtual-delayed-callable");
                yield scheduleDelayed(delay, ctx.wrap(task), virtualExecutor, "virtual-delayed-callable");
            }
        };
    }

    @Override
    public TaskHandle<Void> scheduleAtFixedRate(ExecutionMode mode, Duration initialDelay, Duration period, Runnable task) {
        Objects.requireNonNull(mode, "mode cannot be null");
        Objects.requireNonNull(initialDelay, "initialDelay cannot be null");
        Objects.requireNonNull(period, "period cannot be null");
        Objects.requireNonNull(task, "task cannot be null");
        return switch (mode) {
            case SYNC -> syncDispatcher.scheduleSyncAtFixedRate(initialDelay, period, task);
            case ASYNC -> scheduleFixedRate(initialDelay, period, task, asyncExecutor, "async-periodic");
            case VIRTUAL -> {
                ExecutionContext ctx = ExecutionContext.capture("virtual-periodic");
                yield scheduleFixedRate(initialDelay, period, ctx.wrap(task), virtualExecutor, "virtual-periodic");
            }
        };
    }

    @Override
    public TaskHandle<Void> scheduleWithFixedDelay(ExecutionMode mode, Duration initialDelay, Duration delay, Runnable task) {
        Objects.requireNonNull(mode, "mode cannot be null");
        Objects.requireNonNull(initialDelay, "initialDelay cannot be null");
        Objects.requireNonNull(delay, "delay cannot be null");
        Objects.requireNonNull(task, "task cannot be null");
        return switch (mode) {
            case SYNC -> syncDispatcher.scheduleSyncAtFixedRate(initialDelay, delay, task);
            case ASYNC -> scheduleFixedDelay(initialDelay, delay, task, asyncExecutor, "async-fixed-delay");
            case VIRTUAL -> {
                ExecutionContext ctx = ExecutionContext.capture("virtual-fixed-delay");
                yield scheduleFixedDelay(initialDelay, delay, ctx.wrap(task), virtualExecutor, "virtual-fixed-delay");
            }
        };
    }

    @Override
    public TaskMetrics metrics() {
        long heartbeatAge = Math.max(0L, System.currentTimeMillis() - lastHeartbeatMillis.get());
        return new TaskMetrics(executingTasks.get(), awaitingTasks.get(), loopingTasks.get(), heartbeatAge);
    }

    @Override
    public boolean isClosed() {
        return closed;
    }

    @Override
    public void markShuttingDown() {
        this.shuttingDown = true;
        if (syncDispatcher instanceof BukkitSyncDispatcher bukkitSync) {
            bukkitSync.markShuttingDown();
        }
    }

    @Override
    public void close() {
        markShuttingDown();
        closed = true;
        long deadline = System.nanoTime() + closeWait.toNanos();
        timingExecutor.shutdownNow();
        abandon(virtualExecutor.shutdownNow());
        abandon(asyncExecutor.shutdownNow());
        spawner.stop();
        for (Runnable settler : closeSettlers.toArray(Runnable[]::new)) {
            closeSettlers.remove(settler);
            try {
                settler.run();
            } catch (Throwable t) {
                logger.log(Level.WARNING, "Scheduled task failed to settle at close", t);
            }
        }
        awaitQuiet(deadline);
    }

    /**
     * Waits until no task of this engine is running, up to {@code deadline}. Skipped when called from one of the
     * engine's own threads, which would otherwise wait for itself.
     */
    private void awaitQuiet(long deadline) {
        if (isOwnThread(Thread.currentThread())) {
            return;
        }
        boolean quiet;
        try {
            quiet = awaitTermination(asyncExecutor, deadline)
                    & awaitTermination(virtualExecutor, deadline)
                    & awaitTermination(timingExecutor, deadline)
                    & spawner.awaitExit(deadline);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            quiet = false;
        }
        if (!quiet) {
            logger.warning("Eidos tasks were still running " + closeWait.toMillis()
                    + " ms after the execution engine closed; they may fail once the plugin is unloaded");
        }
    }

    private static boolean awaitTermination(ExecutorService executor, long deadline) throws InterruptedException {
        return executor.awaitTermination(Math.max(0L, deadline - System.nanoTime()), TimeUnit.NANOSECONDS);
    }

    private boolean isOwnThread(Thread thread) {
        return poolThreads.contains(thread) || (thread.isVirtual() && thread.getName().startsWith(virtualPrefix));
    }

    /**
     * Starts a virtual thread for {@code task}. Creating one costs the calling thread a few hundred bytes and
     * about a microsecond, so main-thread callers hand the task to a spawner thread instead; other callers
     * start the thread themselves, which keeps creation parallel under load.
     */
    private void dispatchVirtual(Runnable task) {
        if (syncDispatcher.isMainThread()) {
            spawner.offer(task);
        } else {
            virtualExecutor.execute(task);
        }
    }

    /**
     * One virtual thread that starts virtual threads for tasks queued by the main thread, in queue order.
     * <p>
     * Wake-up protocol: a producer offers, then reads {@code sleeping}; the spawner sets {@code sleeping}, then
     * re-reads the queue before parking. Each side writes before reading the other's state, so either the
     * producer sees {@code sleeping} and unparks, or the spawner sees the task. An unpark before park leaves a
     * permit. Every queued task is polled exactly once, by the spawner or by a close-time drain, so it is
     * started or settled exactly once.
     */
    private final class VirtualSpawner {

        private final ConcurrentLinkedQueue<Runnable> queue = new ConcurrentLinkedQueue<>();
        private final AtomicBoolean sleeping = new AtomicBoolean();
        private final Thread thread = Thread.ofVirtual().name(virtualPrefix + "spawner").unstarted(this::loop);
        private final AtomicBoolean started = new AtomicBoolean();
        private volatile boolean stopped;

        void offer(Runnable task) {
            if (!started.get() && started.compareAndSet(false, true)) {
                thread.start();
            }
            queue.offer(task);
            if (sleeping.get() && sleeping.compareAndSet(true, false)) {
                LockSupport.unpark(thread);
            }
            if (stopped) {
                drainUnstarted();
            }
        }

        void stop() {
            stopped = true;
            LockSupport.unpark(thread);
            drainUnstarted();
        }

        boolean awaitExit(long deadline) throws InterruptedException {
            if (!started.get()) {
                return true;
            }
            long remaining = deadline - System.nanoTime();
            return remaining > 0 && thread.join(Duration.ofNanos(remaining)) || !thread.isAlive();
        }

        private void loop() {
            while (!stopped) {
                Runnable task;
                while ((task = queue.poll()) != null) {
                    start(task);
                }
                sleeping.set(true);
                if (queue.isEmpty() && !stopped) {
                    LockSupport.park(this);
                }
                sleeping.set(false);
            }
            drainUnstarted();
        }

        private void start(Runnable task) {
            try {
                virtualExecutor.execute(task);
            } catch (Throwable t) {
                abandon(List.of(task));
                if (!shuttingDown) {
                    logger.log(Level.WARNING, "Failed to start virtual task", t);
                }
            }
        }

        private void drainUnstarted() {
            List<Runnable> unstarted = new ArrayList<>();
            Runnable task;
            while ((task = queue.poll()) != null) {
                unstarted.add(task);
            }
            if (!unstarted.isEmpty()) {
                abandon(unstarted);
            }
        }
    }

    private static RejectedExecutionException closedBeforeRun() {
        return new RejectedExecutionException("Eidos execution engine closed before the task ran");
    }

    private void abandon(List<Runnable> neverStarted) {
        RejectedExecutionException reason = null;
        for (Runnable dropped : neverStarted) {
            AbandonableTask abandonable = null;
            if (dropped instanceof AbandonableTask direct) {
                abandonable = direct;
            } else if (dropped instanceof LaneTask laneTask) {
                stopAwaiting(laneTask.awaiting);
                if (laneTask.task instanceof AbandonableTask wrapped) {
                    abandonable = wrapped;
                }
            }
            if (abandonable == null) {
                continue;
            }
            if (reason == null) {
                reason = closedBeforeRun();
            }
            try {
                abandonable.abandoned(reason);
            } catch (Throwable t) {
                logger.log(Level.WARNING, "Abandoned task failed to settle", t);
            }
        }
    }

    /**
     * A {@code submit} task: a {@link FutureTask}, so cancellation and interruption keep the JDK's semantics,
     * whose status is failed if the pool drops it unrun at close.
     */
    private final class StatusTask<T> extends FutureTask<Void> implements AbandonableTask {

        private final CompletableFuture<T> status;
        private final AtomicBoolean awaiting;

        private StatusTask(Callable<Void> body, CompletableFuture<T> status, AtomicBoolean awaiting) {
            super(body);
            this.status = status;
            this.awaiting = awaiting;
        }

        @Override
        public void abandoned(Throwable reason) {
            stopAwaiting(awaiting);
            status.completeExceptionally(reason);
        }
    }

    /**
     * Runs {@code task} for {@code status} on a pool thread. If the engine closed before the task started,
     * fails the status without running it, so a failed status from close always means "did not run".
     */
    private <T> Callable<Void> statusBody(Callable<T> task, CompletableFuture<T> status,
                                          AtomicBoolean awaiting, String taskType) {
        return () -> {
            if (closed) {
                stopAwaiting(awaiting);
                status.completeExceptionally(closedBeforeRun());
                return null;
            }
            beginExecution(awaiting);
            try {
                status.complete(task.call());
            } catch (Throwable t) {
                status.completeExceptionally(t);
                if (!shuttingDown) {
                    logger.log(Level.WARNING, "Unhandled scheduler error in " + taskType, t);
                }
            } finally {
                finishExecution();
            }
            return null;
        };
    }

    /**
     * Fire-and-forget wrapper that keeps the original task reachable, so tasks dropped by
     * {@code shutdownNow()} can be told they will never run.
     */
    private final class LaneTask implements Runnable {

        private final Runnable task;
        private final AtomicBoolean awaiting;
        private final String taskType;

        private LaneTask(Runnable task, AtomicBoolean awaiting, String taskType) {
            this.task = task;
            this.awaiting = awaiting;
            this.taskType = taskType;
        }

        @Override
        public void run() {
            beginExecution(awaiting);
            try {
                task.run();
            } catch (Throwable t) {
                logger.log(Level.WARNING, "Unhandled scheduler error in " + taskType, t);
            } finally {
                finishExecution();
            }
        }
    }

    private <T> TaskHandle<T> submitToExecutor(Executor executor, Callable<T> task, String taskType) {
        CompletableFuture<T> status = new CompletableFuture<>();
        if (closed || shuttingDown) {
            status.completeExceptionally(new RejectedExecutionException("Eidos execution engine is closed"));
            return TaskHandle.completed(status);
        }
        AtomicBoolean awaiting = beginAwaiting();
        final StatusTask<T> future = new StatusTask<>(statusBody(task, status, awaiting, taskType), status, awaiting);
        try {
            executor.execute(future);
        } catch (Throwable t) {
            stopAwaiting(awaiting);
            status.completeExceptionally(t);
            if (!shuttingDown) {
                logger.log(Level.WARNING, "Failed to submit " + taskType + " task", t);
            }
            return TaskHandle.completed(status);
        }
        return new DefaultTaskHandle<>(status, mayInterrupt -> {
            boolean cancelled = future.cancel(mayInterrupt);
            if (cancelled) {
                stopAwaiting(awaiting);
            }
            if (cancelled && !status.isDone()) {
                status.cancel(mayInterrupt);
            }
            return cancelled;
        });
    }

    /**
     * Hands {@code task} to the main thread. Returns {@code false} only if the main thread is unavailable up
     * front; once accepted, the task either runs or, if it is an {@link AbandonableTask} the dispatcher drops
     * unrun (shutdown, plugin disable), is told so through {@link AbandonableTask#abandoned}.
     */
    private boolean executeSync(Runnable task) {
        if (closed || shuttingDown || !syncDispatcher.isAvailable()) {
            return false;
        }
        SyncHop hop = new SyncHop(task);
        syncDispatcher.runSync(hop).whenComplete(hop);
        return true;
    }

    /** One fire-and-forget SYNC hop: tells a dropped-unrun task it was abandoned, and reports task failures. */
    private final class SyncHop implements Runnable, BiConsumer<Void, Throwable> {

        private final Runnable task;
        private volatile boolean started;

        private SyncHop(Runnable task) {
            this.task = task;
        }

        @Override
        public void run() {
            started = true;
            task.run();
        }

        @Override
        public void accept(Void ignored, Throwable failure) {
            if (failure == null) {
                return;
            }
            if (started) {
                reportUnhandled("SYNC task", failure);
            } else if (task instanceof AbandonableTask abandonable) {
                try {
                    abandonable.abandoned(failure);
                } catch (Throwable t) {
                    logger.log(Level.WARNING, "Abandoned SYNC task failed to settle", t);
                }
            }
        }
    }

    private boolean executeOn(Executor executor, Runnable task, String taskType) {
        if (closed || shuttingDown) {
            return false;
        }
        AtomicBoolean awaiting = beginAwaiting();
        try {
            executor.execute(new LaneTask(task, awaiting, taskType));
            return true;
        } catch (Throwable t) {
            stopAwaiting(awaiting);
            if (!shuttingDown) {
                logger.log(Level.WARNING, "Failed to execute " + taskType + " task", t);
            }
            return false;
        }
    }

    private static final int TIMER_PENDING = 0;
    private static final int TIMER_DISPATCHED = 1;
    private static final int TIMER_SETTLED = 2;

    /**
     * One-shot delayed task. {@code state} decides, by a single CAS, whether the timer dispatches the task or
     * cancel/close settles it, so a task is never both run and reported as not run.
     */
    private <T> TaskHandle<T> scheduleDelayed(Duration delay, Callable<T> task, ExecutorService executor, String taskType) {
        CompletableFuture<T> status = new CompletableFuture<>();
        if (closed || shuttingDown) {
            status.completeExceptionally(new RejectedExecutionException("Eidos execution engine is closed"));
            return TaskHandle.completed(status);
        }
        long delayNanos = Math.max(0L, delay.toNanos());
        AtomicInteger state = new AtomicInteger(TIMER_PENDING);
        AtomicReference<Future<?>> delegateRef = new AtomicReference<>();
        AtomicBoolean awaiting = beginAwaiting();
        Runnable settleUnrun = () -> {
            if (state.compareAndSet(TIMER_PENDING, TIMER_SETTLED)) {
                stopAwaiting(awaiting);
                status.completeExceptionally(closedBeforeRun());
            }
        };
        // Registered before scheduling: a timer scheduled before close is always found by close(), and one
        // scheduled after close is rejected and settled below.
        closeSettlers.add(settleUnrun);
        final ScheduledFuture<?> timerFuture;
        try {
            timerFuture = timingExecutor.schedule(() -> {
                closeSettlers.remove(settleUnrun);
                if (closed) {
                    settleUnrun.run();
                    return;
                }
                if (!state.compareAndSet(TIMER_PENDING, TIMER_DISPATCHED)) {
                    return;
                }
                StatusTask<T> delegate = new StatusTask<>(statusBody(task, status, awaiting, taskType), status, awaiting);
                delegateRef.set(delegate);
                try {
                    executor.execute(delegate);
                } catch (Throwable t) {
                    stopAwaiting(awaiting);
                    status.completeExceptionally(closed ? closedBeforeRun() : t);
                    if (!shuttingDown) {
                        logger.log(Level.WARNING, "Failed to dispatch delayed " + taskType + " task", t);
                    }
                }
            }, delayNanos, TimeUnit.NANOSECONDS);
        } catch (Throwable t) {
            closeSettlers.remove(settleUnrun);
            if (state.compareAndSet(TIMER_PENDING, TIMER_SETTLED)) {
                stopAwaiting(awaiting);
                status.completeExceptionally(closed ? closedBeforeRun() : t);
            }
            return TaskHandle.completed(status);
        }

        return new DefaultTaskHandle<>(status, mayInterrupt -> {
            if (status.isDone()) {
                return false;
            }
            if (state.compareAndSet(TIMER_PENDING, TIMER_SETTLED)) {
                closeSettlers.remove(settleUnrun);
                timerFuture.cancel(false);
                stopAwaiting(awaiting);
                status.cancel(mayInterrupt);
                return true;
            }
            Future<?> delegate = delegateRef.get();
            if (delegate != null && delegate.cancel(mayInterrupt)) {
                stopAwaiting(awaiting);
                status.cancel(mayInterrupt);
                return true;
            }
            return false;
        });
    }

    private TaskHandle<Void> scheduleFixedRate(Duration initialDelay, Duration period, Runnable task,
                                               ExecutorService executor, String taskType) {
        CompletableFuture<Void> status = new CompletableFuture<>();
        if (closed || shuttingDown) {
            status.completeExceptionally(new RejectedExecutionException("Eidos execution engine is closed"));
            return TaskHandle.completed(status);
        }
        AtomicBoolean looping = beginLooping();
        AtomicBoolean inFlight = new AtomicBoolean(false);
        AtomicReference<Future<?>> runningDelegate = new AtomicReference<>();
        AtomicReference<ScheduledFuture<?>> timerRef = new AtomicReference<>();
        long delayNanos = Math.max(0L, initialDelay.toNanos());
        long periodNanos = Math.max(1L, period.toNanos());
        Runnable settleOnClose = () -> {
            stopLooping(looping);
            status.completeExceptionally(new RejectedExecutionException("Eidos execution engine closed; periodic task stopped"));
        };
        closeSettlers.add(settleOnClose);

        try {
            ScheduledFuture<?> future = timingExecutor.scheduleAtFixedRate(() -> {
                if (status.isDone() || closed || !inFlight.compareAndSet(false, true)) {
                    return;
                }
                try {
                    Future<?> submitted = executor.submit(() -> {
                        beginExecution(null);
                        try {
                            task.run();
                        } catch (Throwable t) {
                            logger.log(Level.WARNING, "Unhandled periodic error in " + taskType, t);
                        } finally {
                            inFlight.set(false);
                            finishExecution();
                        }
                    });
                    runningDelegate.set(submitted);
                } catch (Throwable t) {
                    inFlight.set(false);
                    stopLooping(looping);
                    closeSettlers.remove(settleOnClose);
                    ScheduledFuture<?> self = timerRef.get();
                    if (self != null) {
                        self.cancel(false);
                    }
                    status.completeExceptionally(closed ? closedBeforeRun() : t);
                }
            }, delayNanos, periodNanos, TimeUnit.NANOSECONDS);
            timerRef.set(future);
            return new DefaultTaskHandle<>(status, mayInterrupt -> {
                closeSettlers.remove(settleOnClose);
                boolean cancelled = future.cancel(mayInterrupt);
                Future<?> delegate = runningDelegate.get();
                if (delegate != null) {
                    cancelled |= delegate.cancel(mayInterrupt);
                }
                if (cancelled && !status.isDone()) {
                    status.cancel(mayInterrupt);
                }
                if (cancelled) {
                    stopLooping(looping);
                }
                return cancelled;
            });
        } catch (Throwable t) {
            closeSettlers.remove(settleOnClose);
            stopLooping(looping);
            status.completeExceptionally(t);
            return TaskHandle.completed(status);
        }
    }

    private TaskHandle<Void> scheduleFixedDelay(Duration initialDelay, Duration delay, Runnable task,
                                                ExecutorService executor, String taskType) {
        CompletableFuture<Void> status = new CompletableFuture<>();
        if (closed || shuttingDown) {
            status.completeExceptionally(new RejectedExecutionException("Eidos execution engine is closed"));
            return TaskHandle.completed(status);
        }
        AtomicBoolean looping = beginLooping();
        AtomicBoolean cancelledFlag = new AtomicBoolean(false);
        AtomicReference<ScheduledFuture<?>> currentTimer = new AtomicReference<>();
        AtomicReference<Future<?>> currentDelegate = new AtomicReference<>();
        long initialNanos = Math.max(0L, initialDelay.toNanos());
        long delayNanos = Math.max(1L, delay.toNanos());
        Runnable settleOnClose = () -> {
            stopLooping(looping);
            status.completeExceptionally(new RejectedExecutionException("Eidos execution engine closed; periodic task stopped"));
        };
        closeSettlers.add(settleOnClose);

        Runnable[] scheduleNext = new Runnable[1];
        Runnable trigger = () -> {
            if (cancelledFlag.get() || closed) {
                return;
            }
            try {
                Future<?> submitted = executor.submit(() -> {
                    if (cancelledFlag.get() || closed) {
                        return;
                    }
                    beginExecution(null);
                    try {
                        task.run();
                    } catch (Throwable t) {
                        logger.log(Level.WARNING, "Unhandled fixed-delay error in " + taskType, t);
                    } finally {
                        finishExecution();
                        if (!cancelledFlag.get() && !closed) {
                            scheduleNext[0].run();
                        }
                    }
                });
                currentDelegate.set(submitted);
            } catch (Throwable t) {
                closeSettlers.remove(settleOnClose);
                stopLooping(looping);
                status.completeExceptionally(closed ? closedBeforeRun() : t);
            }
        };
        scheduleNext[0] = () -> {
            if (cancelledFlag.get() || closed) {
                return;
            }
            try {
                currentTimer.set(timingExecutor.schedule(trigger, delayNanos, TimeUnit.NANOSECONDS));
            } catch (Throwable t) {
                closeSettlers.remove(settleOnClose);
                stopLooping(looping);
                status.completeExceptionally(closed ? closedBeforeRun() : t);
            }
        };

        try {
            currentTimer.set(timingExecutor.schedule(trigger, initialNanos, TimeUnit.NANOSECONDS));
        } catch (Throwable t) {
            closeSettlers.remove(settleOnClose);
            stopLooping(looping);
            status.completeExceptionally(t);
            return TaskHandle.completed(status);
        }

        return new DefaultTaskHandle<>(status, mayInterrupt -> {
            closeSettlers.remove(settleOnClose);
            boolean firstCancel = cancelledFlag.compareAndSet(false, true);
            ScheduledFuture<?> timer = currentTimer.get();
            boolean cancelled = timer != null && timer.cancel(mayInterrupt);
            Future<?> delegate = currentDelegate.get();
            if (delegate != null) {
                cancelled |= delegate.cancel(mayInterrupt);
            }
            if (firstCancel) {
                stopLooping(looping);
                if (!status.isDone()) {
                    status.cancel(mayInterrupt);
                }
            }
            return firstCancel || cancelled;
        });
    }

    private AtomicBoolean beginAwaiting() {
        awaitingTasks.incrementAndGet();
        return new AtomicBoolean(true);
    }

    private void stopAwaiting(AtomicBoolean awaiting) {
        if (awaiting != null && awaiting.compareAndSet(true, false)) {
            awaitingTasks.decrementAndGet();
        }
    }

    private AtomicBoolean beginLooping() {
        loopingTasks.incrementAndGet();
        return new AtomicBoolean(true);
    }

    private void stopLooping(AtomicBoolean looping) {
        if (looping.compareAndSet(true, false)) {
            loopingTasks.decrementAndGet();
        }
    }

    private void beginExecution(AtomicBoolean awaiting) {
        stopAwaiting(awaiting);
        executingTasks.incrementAndGet();
    }

    private void finishExecution() {
        executingTasks.decrementAndGet();
    }

    private static ThreadFactory namedFactory(String baseName, Set<Thread> registry) {
        AtomicInteger sequence = new AtomicInteger(1);
        return runnable -> {
            Thread[] self = new Thread[1];
            Thread thread = new Thread(() -> {
                try {
                    runnable.run();
                } finally {
                    registry.remove(self[0]);
                }
            }, baseName + "-" + sequence.getAndIncrement());
            self[0] = thread;
            thread.setDaemon(true);
            registry.add(thread);
            return thread;
        };
    }

    @FunctionalInterface
    private interface CancelAction {
        boolean cancel(boolean mayInterruptIfRunning);
    }

    private record DefaultTaskHandle<T>(CompletableFuture<T> status, CancelAction cancelAction) implements TaskHandle<T> {
        @Override
        public boolean cancel(boolean mayInterruptIfRunning) {
            return cancelAction.cancel(mayInterruptIfRunning);
        }
    }

    private record DelegatingHandle<T>(CompletableFuture<T> status, TaskHandle<Void> delegate) implements TaskHandle<T> {
        @Override
        public boolean cancel(boolean mayInterruptIfRunning) {
            boolean cancelled = delegate.cancel(mayInterruptIfRunning);
            if (cancelled && !status.isDone()) {
                status.cancel(mayInterruptIfRunning);
            }
            return cancelled;
        }
    }
}
