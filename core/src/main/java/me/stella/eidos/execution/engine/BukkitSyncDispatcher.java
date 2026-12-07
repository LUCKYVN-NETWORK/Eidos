package me.stella.eidos.execution.engine;

import me.stella.eidos.execution.contract.SyncDispatcher;
import me.stella.eidos.execution.contract.TaskHandle;
import org.bukkit.Bukkit;
import org.bukkit.plugin.Plugin;
import org.bukkit.scheduler.BukkitTask;

import java.time.Duration;
import java.util.Objects;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Bukkit main-thread dispatcher with fast-path inline execution when already on the primary thread.
 */
public final class BukkitSyncDispatcher implements SyncDispatcher {

    private final Plugin plugin;
    private volatile boolean shuttingDown;

    public BukkitSyncDispatcher(Plugin plugin) {
        this.plugin = Objects.requireNonNull(plugin, "plugin cannot be null");
    }

    public void markShuttingDown() {
        this.shuttingDown = true;
    }

    @Override
    public boolean isMainThread() {
        return Bukkit.isPrimaryThread();
    }

    @Override
    public boolean isAvailable() {
        return !shuttingDown && plugin.isEnabled();
    }

    @Override
    public CompletableFuture<Void> runSync(Runnable task) {
        Objects.requireNonNull(task, "task cannot be null");
        CompletableFuture<Void> output = new CompletableFuture<>();
        if (Bukkit.isPrimaryThread()) {
            try {
                task.run();
                output.complete(null);
            } catch (Throwable t) {
                output.completeExceptionally(t);
            }
            return output;
        }
        if (!isAvailable()) {
            output.completeExceptionally(unavailableException());
            return output;
        }
        try {
            Bukkit.getScheduler().runTask(plugin, () -> {
                try {
                    task.run();
                    output.complete(null);
                } catch (Throwable t) {
                    output.completeExceptionally(t);
                }
            });
        } catch (Throwable t) {
            output.completeExceptionally(t);
        }
        return output;
    }

    @Override
    public <T> CompletableFuture<T> callSync(Callable<T> task) {
        Objects.requireNonNull(task, "task cannot be null");
        CompletableFuture<T> output = new CompletableFuture<>();
        if (Bukkit.isPrimaryThread()) {
            try {
                output.complete(task.call());
            } catch (Throwable t) {
                output.completeExceptionally(t);
            }
            return output;
        }
        if (!isAvailable()) {
            output.completeExceptionally(unavailableException());
            return output;
        }
        try {
            Bukkit.getScheduler().runTask(plugin, () -> {
                try {
                    output.complete(task.call());
                } catch (Throwable t) {
                    output.completeExceptionally(t);
                }
            });
        } catch (Throwable t) {
            output.completeExceptionally(t);
        }
        return output;
    }

    @Override
    public TaskHandle<Void> scheduleSync(Duration delay, Runnable task) {
        Objects.requireNonNull(delay, "delay cannot be null");
        Objects.requireNonNull(task, "task cannot be null");
        CompletableFuture<Void> status = new CompletableFuture<>();
        if (!isAvailable()) {
            status.completeExceptionally(unavailableException());
            return TaskHandle.completed(status);
        }
        long ticks = toTicks(delay, false);
        try {
            BukkitTask bukkitTask = Bukkit.getScheduler().runTaskLater(plugin, () -> {
                try {
                    task.run();
                    status.complete(null);
                } catch (Throwable t) {
                    status.completeExceptionally(t);
                }
            }, ticks);
            return wrapBukkitTask(bukkitTask, status);
        } catch (Throwable t) {
            status.completeExceptionally(t);
            return TaskHandle.completed(status);
        }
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
        long delayTicks = toTicks(initialDelay, false);
        long periodTicks = toTicks(period, true);
        try {
            BukkitTask bukkitTask = Bukkit.getScheduler().runTaskTimer(plugin, task, delayTicks, periodTicks);
            return wrapBukkitTask(bukkitTask, status);
        } catch (Throwable t) {
            status.completeExceptionally(t);
            return TaskHandle.completed(status);
        }
    }

    private static long toTicks(Duration duration, boolean minimumOne) {
        long millis = Math.max(0L, duration.toMillis());
        if (millis == 0L) {
            return minimumOne ? 1L : 0L;
        }
        return Math.max(1L, Math.round(millis / 50.0d));
    }

    private static TaskHandle<Void> wrapBukkitTask(BukkitTask bukkitTask, CompletableFuture<Void> status) {
        AtomicBoolean cancelled = new AtomicBoolean(false);
        return new TaskHandle<>() {
            @Override
            public boolean cancel(boolean mayInterruptIfRunning) {
                if (cancelled.compareAndSet(false, true)) {
                    bukkitTask.cancel();
                    if (!status.isDone()) {
                        status.cancel(mayInterruptIfRunning);
                    }
                    return true;
                }
                return false;
            }

            @Override
            public CompletableFuture<Void> status() {
                return status;
            }
        };
    }

    private IllegalStateException unavailableException() {
        return new IllegalStateException("Cannot dispatch SYNC task while " + plugin.getName() + " is disabled or shutting down");
    }
}
