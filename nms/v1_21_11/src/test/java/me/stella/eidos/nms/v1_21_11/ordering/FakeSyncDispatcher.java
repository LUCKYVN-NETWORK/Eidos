package me.stella.eidos.nms.v1_21_11.ordering;

import me.stella.eidos.execution.contract.SyncDispatcher;
import me.stella.eidos.execution.contract.TaskHandle;

import java.time.Duration;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Deterministic single-thread main-server simulator for offline unit/integration tests.
 */
final class FakeSyncDispatcher implements SyncDispatcher, AutoCloseable {

    private final ExecutorService mainExecutor;
    private final ScheduledExecutorService mainTimer;
    private volatile Thread mainThread;
    private volatile boolean available = true;

    public FakeSyncDispatcher() {
        this.mainExecutor = Executors.newSingleThreadExecutor(r -> {
            Thread t = new Thread(r, "FakeServerMain");
            t.setDaemon(true);
            mainThread = t;
            return t;
        });
        this.mainTimer = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, "FakeServerTimer");
            t.setDaemon(true);
            return t;
        });
    }

    public void setAvailable(boolean available) {
        this.available = available;
    }

    @Override
    public boolean isMainThread() {
        return Thread.currentThread() == mainThread;
    }

    @Override
    public boolean isAvailable() {
        return available;
    }

    @Override
    public CompletableFuture<Void> runSync(Runnable task) {
        CompletableFuture<Void> out = new CompletableFuture<>();
        if (isMainThread()) {
            try {
                task.run();
                out.complete(null);
            } catch (Throwable t) {
                out.completeExceptionally(t);
            }
            return out;
        }
        if (!available) {
            out.completeExceptionally(new IllegalStateException("FakeSyncDispatcher unavailable"));
            return out;
        }
        mainExecutor.execute(() -> {
            try {
                task.run();
                out.complete(null);
            } catch (Throwable t) {
                out.completeExceptionally(t);
            }
        });
        return out;
    }

    @Override
    public <T> CompletableFuture<T> callSync(Callable<T> task) {
        CompletableFuture<T> out = new CompletableFuture<>();
        if (isMainThread()) {
            try {
                out.complete(task.call());
            } catch (Throwable t) {
                out.completeExceptionally(t);
            }
            return out;
        }
        if (!available) {
            out.completeExceptionally(new IllegalStateException("FakeSyncDispatcher unavailable"));
            return out;
        }
        mainExecutor.execute(() -> {
            try {
                out.complete(task.call());
            } catch (Throwable t) {
                out.completeExceptionally(t);
            }
        });
        return out;
    }

    @Override
    public TaskHandle<Void> scheduleSync(Duration delay, Runnable task) {
        CompletableFuture<Void> status = new CompletableFuture<>();
        if (!available) {
            status.completeExceptionally(new IllegalStateException("FakeSyncDispatcher unavailable"));
            return TaskHandle.completed(status);
        }
        ScheduledFuture<?> future = mainTimer.schedule(() -> runSync(task).whenComplete((v, err) -> {
            if (err != null) {
                status.completeExceptionally(err);
            } else {
                status.complete(null);
            }
        }), Math.max(0L, delay.toMillis()), TimeUnit.MILLISECONDS);
        return wrap(future, status);
    }

    @Override
    public TaskHandle<Void> scheduleSyncAtFixedRate(Duration initialDelay, Duration period, Runnable task) {
        CompletableFuture<Void> status = new CompletableFuture<>();
        if (!available) {
            status.completeExceptionally(new IllegalStateException("FakeSyncDispatcher unavailable"));
            return TaskHandle.completed(status);
        }
        ScheduledFuture<?> future = mainTimer.scheduleAtFixedRate(
                () -> runSync(task),
                Math.max(0L, initialDelay.toMillis()),
                Math.max(1L, period.toMillis()),
                TimeUnit.MILLISECONDS
        );
        return wrap(future, status);
    }

    private static TaskHandle<Void> wrap(ScheduledFuture<?> future, CompletableFuture<Void> status) {
        AtomicBoolean cancelled = new AtomicBoolean();
        return new TaskHandle<>() {
            @Override
            public boolean cancel(boolean mayInterruptIfRunning) {
                if (cancelled.compareAndSet(false, true)) {
                    future.cancel(mayInterruptIfRunning);
                    status.cancel(mayInterruptIfRunning);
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

    @Override
    public void close() {
        available = false;
        mainTimer.shutdownNow();
        mainExecutor.shutdownNow();
    }
}
