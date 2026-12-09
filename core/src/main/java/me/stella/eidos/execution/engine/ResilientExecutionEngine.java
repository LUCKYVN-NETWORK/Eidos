package me.stella.eidos.execution.engine;

import me.stella.eidos.execution.contract.AbandonableTask;
import me.stella.eidos.execution.contract.EidosExecutor;
import me.stella.eidos.execution.contract.ExecutionContext;
import me.stella.eidos.execution.contract.ExecutionMode;
import me.stella.eidos.execution.contract.SyncDispatcher;
import me.stella.eidos.execution.contract.TaskHandle;
import me.stella.eidos.execution.contract.TaskMetrics;

import java.time.Duration;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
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
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * Three-lane execution engine isolating timing triggers, bounded CPU async pools,
 * Java 21 virtual threads, and main-thread Bukkit dispatch.
 */
public final class ResilientExecutionEngine implements EidosExecutor {

    private final Logger logger;
    private final SyncDispatcher syncDispatcher;
    private final ExecutorService asyncExecutor;
    private final ExecutorService virtualExecutor;
    private final ScheduledExecutorService timingExecutor;

    private final AtomicLong lastHeartbeatMillis = new AtomicLong(System.currentTimeMillis());
    private final AtomicInteger executingTasks = new AtomicInteger();
    private final AtomicInteger awaitingTasks = new AtomicInteger();
    private final AtomicInteger loopingTasks = new AtomicInteger();
    private volatile boolean shuttingDown;
    private volatile boolean closed;

    public ResilientExecutionEngine(Logger logger, SyncDispatcher syncDispatcher, int asyncThreadCount) {
        this.logger = Objects.requireNonNull(logger, "logger cannot be null");
        this.syncDispatcher = Objects.requireNonNull(syncDispatcher, "syncDispatcher cannot be null");
        int safeAsyncThreads = Math.max(2, Math.min(32, asyncThreadCount));
        this.asyncExecutor = Executors.newFixedThreadPool(safeAsyncThreads, namedFactory("eidos-async"));
        this.virtualExecutor = Executors.newThreadPerTaskExecutor(
                Thread.ofVirtual().name("eidos-virtual-", 0).factory()
        );
        ScheduledThreadPoolExecutor timer = new ScheduledThreadPoolExecutor(
                Math.max(2, Math.min(4, safeAsyncThreads)),
                namedFactory("eidos-timer")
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
                yield submitToExecutor(virtualExecutor, ctx.wrap(() -> {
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
                yield submitToExecutor(virtualExecutor, ctx.wrap(task), "virtual-callable");
            }
        };
    }

    @Override
    public void execute(ExecutionMode mode, Runnable task) {
        Objects.requireNonNull(mode, "mode cannot be null");
        Objects.requireNonNull(task, "task cannot be null");
        switch (mode) {
            case SYNC -> syncDispatcher.runSync(task);
            case ASYNC -> executeOn(asyncExecutor, task, "async-fire");
            case VIRTUAL -> {
                ExecutionContext ctx = ExecutionContext.capture("virtual-fire");
                executeOn(virtualExecutor, ctx.wrap(task), "virtual-fire");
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
            case SYNC -> !syncDispatcher.runSync(task).isCompletedExceptionally();
            case ASYNC -> executeOn(asyncExecutor, task, "async-fire");
            case VIRTUAL -> executeOn(virtualExecutor, task, "virtual-fire");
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
        timingExecutor.shutdownNow();
        abandon(virtualExecutor.shutdownNow());
        abandon(asyncExecutor.shutdownNow());
    }

    private void abandon(List<Runnable> neverStarted) {
        RejectedExecutionException reason = null;
        for (Runnable dropped : neverStarted) {
            if (dropped instanceof LaneTask laneTask && laneTask.task instanceof AbandonableTask abandonable) {
                if (reason == null) {
                    reason = new RejectedExecutionException("Eidos execution engine closed before the task ran");
                }
                try {
                    abandonable.abandoned(reason);
                } catch (Throwable t) {
                    logger.log(Level.WARNING, "Abandoned " + laneTask.taskType + " task failed to settle", t);
                }
            }
        }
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

    private <T> TaskHandle<T> submitToExecutor(ExecutorService executor, Callable<T> task, String taskType) {
        CompletableFuture<T> status = new CompletableFuture<>();
        if (closed || shuttingDown) {
            status.completeExceptionally(new IllegalStateException("Eidos execution engine is closed"));
            return TaskHandle.completed(status);
        }
        AtomicBoolean awaiting = beginAwaiting();
        final Future<?> future;
        try {
            future = executor.submit(() -> {
                beginExecution(awaiting);
                try {
                    T result = task.call();
                    status.complete(result);
                    return result;
                } catch (Throwable t) {
                    status.completeExceptionally(t);
                    logger.log(Level.WARNING, "Unhandled scheduler error in " + taskType, t);
                    return null;
                } finally {
                    finishExecution();
                }
            });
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

    private <T> TaskHandle<T> scheduleDelayed(Duration delay, Callable<T> task, ExecutorService executor, String taskType) {
        CompletableFuture<T> status = new CompletableFuture<>();
        if (closed || shuttingDown) {
            status.completeExceptionally(new IllegalStateException("Eidos execution engine is closed"));
            return TaskHandle.completed(status);
        }
        long delayNanos = Math.max(0L, delay.toNanos());
        AtomicBoolean cancelledFlag = new AtomicBoolean(false);
        AtomicReference<Future<?>> delegateRef = new AtomicReference<>();
        AtomicBoolean awaiting = beginAwaiting();
        final ScheduledFuture<?> timerFuture;
        try {
            timerFuture = timingExecutor.schedule(() -> {
                if (cancelledFlag.get() || status.isCancelled() || closed) {
                    stopAwaiting(awaiting);
                    return;
                }
                try {
                    Future<?> delegate = executor.submit(() -> {
                        if (cancelledFlag.get() || closed) {
                            stopAwaiting(awaiting);
                            return;
                        }
                        beginExecution(awaiting);
                        try {
                            status.complete(task.call());
                        } catch (Throwable t) {
                            status.completeExceptionally(t);
                            logger.log(Level.WARNING, "Unhandled scheduler error in " + taskType, t);
                        } finally {
                            finishExecution();
                        }
                    });
                    delegateRef.set(delegate);
                    if (cancelledFlag.get()) {
                        delegate.cancel(true);
                    }
                } catch (Throwable t) {
                    stopAwaiting(awaiting);
                    status.completeExceptionally(t);
                    if (!shuttingDown) {
                        logger.log(Level.WARNING, "Failed to dispatch delayed " + taskType + " task", t);
                    }
                }
            }, delayNanos, TimeUnit.NANOSECONDS);
        } catch (Throwable t) {
            stopAwaiting(awaiting);
            status.completeExceptionally(t);
            return TaskHandle.completed(status);
        }

        return new DefaultTaskHandle<>(status, mayInterrupt -> {
            if (status.isDone()) {
                return false;
            }
            boolean firstCancel = cancelledFlag.compareAndSet(false, true);
            boolean cancelled = timerFuture.cancel(mayInterrupt);
            Future<?> delegate = delegateRef.get();
            if (delegate != null) {
                cancelled |= delegate.cancel(mayInterrupt);
            }
            if (firstCancel || cancelled) {
                stopAwaiting(awaiting);
                if (!status.isDone()) {
                    status.cancel(mayInterrupt);
                }
            }
            return firstCancel || cancelled;
        });
    }

    private TaskHandle<Void> scheduleFixedRate(Duration initialDelay, Duration period, Runnable task,
                                               ExecutorService executor, String taskType) {
        CompletableFuture<Void> status = new CompletableFuture<>();
        if (closed || shuttingDown) {
            status.completeExceptionally(new IllegalStateException("Eidos execution engine is closed"));
            return TaskHandle.completed(status);
        }
        AtomicBoolean looping = beginLooping();
        AtomicBoolean inFlight = new AtomicBoolean(false);
        AtomicReference<Future<?>> runningDelegate = new AtomicReference<>();
        AtomicReference<ScheduledFuture<?>> timerRef = new AtomicReference<>();
        long delayNanos = Math.max(0L, initialDelay.toNanos());
        long periodNanos = Math.max(1L, period.toNanos());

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
                    ScheduledFuture<?> self = timerRef.get();
                    if (self != null) {
                        self.cancel(false);
                    }
                    status.completeExceptionally(t);
                }
            }, delayNanos, periodNanos, TimeUnit.NANOSECONDS);
            timerRef.set(future);
            return new DefaultTaskHandle<>(status, mayInterrupt -> {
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
            stopLooping(looping);
            status.completeExceptionally(t);
            return TaskHandle.completed(status);
        }
    }

    private TaskHandle<Void> scheduleFixedDelay(Duration initialDelay, Duration delay, Runnable task,
                                                ExecutorService executor, String taskType) {
        CompletableFuture<Void> status = new CompletableFuture<>();
        if (closed || shuttingDown) {
            status.completeExceptionally(new IllegalStateException("Eidos execution engine is closed"));
            return TaskHandle.completed(status);
        }
        AtomicBoolean looping = beginLooping();
        AtomicBoolean cancelledFlag = new AtomicBoolean(false);
        AtomicReference<ScheduledFuture<?>> currentTimer = new AtomicReference<>();
        AtomicReference<Future<?>> currentDelegate = new AtomicReference<>();
        long initialNanos = Math.max(0L, initialDelay.toNanos());
        long delayNanos = Math.max(1L, delay.toNanos());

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
                stopLooping(looping);
                status.completeExceptionally(t);
            }
        };
        scheduleNext[0] = () -> {
            if (cancelledFlag.get() || closed) {
                return;
            }
            try {
                currentTimer.set(timingExecutor.schedule(trigger, delayNanos, TimeUnit.NANOSECONDS));
            } catch (Throwable t) {
                stopLooping(looping);
                status.completeExceptionally(t);
            }
        };

        try {
            currentTimer.set(timingExecutor.schedule(trigger, initialNanos, TimeUnit.NANOSECONDS));
        } catch (Throwable t) {
            stopLooping(looping);
            status.completeExceptionally(t);
            return TaskHandle.completed(status);
        }

        return new DefaultTaskHandle<>(status, mayInterrupt -> {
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

    private static ThreadFactory namedFactory(String baseName) {
        AtomicInteger sequence = new AtomicInteger(1);
        return runnable -> {
            Thread thread = new Thread(runnable, baseName + "-" + sequence.getAndIncrement());
            thread.setDaemon(true);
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
