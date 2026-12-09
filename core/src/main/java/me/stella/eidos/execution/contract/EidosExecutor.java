package me.stella.eidos.execution.contract;

import me.stella.eidos.execution.flow.LaneFlow;

import java.time.Duration;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import java.util.Objects;
import java.util.concurrent.CompletionStage;
import java.util.function.Consumer;
import java.util.function.Function;

/**
 * Unified execution contract parameterized by {@link ExecutionMode}.
 */
public interface EidosExecutor extends AutoCloseable {

    boolean isMainThread();

    default void assertMainThread(String operation) {
        if (!isMainThread()) {
            throw new IllegalStateException(
                    "Operation '" + operation + "' must run on the main server thread (current="
                            + Thread.currentThread().getName() + ")"
            );
        }
    }

    TaskHandle<Void> submit(ExecutionMode mode, Runnable task);

    <T> TaskHandle<T> submit(ExecutionMode mode, Callable<T> task);

    default CompletableFuture<Void> run(ExecutionMode mode, Runnable task) {
        return submit(mode, task).status();
    }

    default <T> CompletableFuture<T> supply(ExecutionMode mode, Callable<T> task) {
        return submit(mode, task).status();
    }

    void execute(ExecutionMode mode, Runnable task);

    /**
     * Hands {@code task} to {@code mode} as-is, without class loader propagation, and reports whether the lane
     * accepted it. Returns {@code false} when the engine is closed or shutting down, the lane rejects the task,
     * or the main thread is unavailable for {@code SYNC}. The task must not throw: a {@code SYNC} task run in
     * place on the main thread that throws is also reported as not accepted.
     * <p>
     * An accepted task can still be dropped unrun if the engine closes while it is queued; implement
     * {@link AbandonableTask} to be told.
     */
    default boolean tryExecute(ExecutionMode mode, Runnable task) {
        if (isClosed()) {
            return false;
        }
        execute(mode, task);
        return true;
    }

    /**
     * Starts {@code flow} with {@code input}. See {@link LaneFlow} for lane hand-off, failure and cancellation
     * behavior.
     */
    default <I, O> TaskHandle<O> start(LaneFlow<I, O> flow, I input) {
        return flow.startOn(this, input);
    }

    /**
     * Starts an input-less {@code flow}, typically one created with {@link LaneFlow#supply} or
     * {@link LaneFlow#run}.
     */
    default <O> TaskHandle<O> start(LaneFlow<Void, O> flow) {
        return flow.startOn(this, null);
    }

    /**
     * Runs {@code flow} with {@code input} and no result future; unhandled failures go to
     * {@link #reportUnhandled}. See {@link LaneFlow#fireOn}.
     */
    default <I> void fire(LaneFlow<I, ?> flow, I input) {
        flow.fireOn(this, input, null);
    }

    /**
     * Runs an input-less {@code flow} with no result future; unhandled failures go to {@link #reportUnhandled}.
     */
    default void fire(LaneFlow<Void, ?> flow) {
        flow.fireOn(this, null, null);
    }

    /**
     * Runs {@code flow} with {@code input} and no result future; unhandled failures, including rejection by a
     * lane, go to {@code onFailure} on whichever thread ends the run.
     */
    default <I> void fire(LaneFlow<I, ?> flow, I input, Consumer<? super Throwable> onFailure) {
        flow.fireOn(this, input, Objects.requireNonNull(onFailure, "onFailure"));
    }

    /**
     * Receives failures nobody else handles, such as from {@link #fire} runs. The default hands them to the
     * calling thread's uncaught exception handler; implementations log them.
     */
    default void reportUnhandled(String source, Throwable failure) {
        Thread thread = Thread.currentThread();
        thread.getUncaughtExceptionHandler().uncaughtException(thread,
                new IllegalStateException("Unhandled failure in " + source, failure));
    }

    /**
     * Starts {@code flow} with the value of {@code source} once it completes, without blocking.
     */
    default <I, O> TaskHandle<O> startAfter(LaneFlow<I, O> flow, CompletionStage<? extends I> source) {
        return flow.startAfter(this, source);
    }

    /**
     * One-off lane switch: when {@code source} completes, applies {@code fn} to its value on {@code lane} and
     * completes the returned future with the result. A failed or cancelled {@code source} fails the returned
     * future without running {@code fn}.
     * <p>
     * Builds a single-item {@link LaneFlow} per call. For chains of several lanes, or on hot paths, build a
     * {@link LaneFlow} once and {@link #startAfter start} it instead.
     */
    default <T, R> CompletableFuture<R> switchLane(CompletionStage<T> source,
                                                   ExecutionMode lane,
                                                   Function<? super T, ? extends R> fn) {
        return LaneFlow.<T>input().<R>thenApply(lane, fn).startAfter(this, source).status();
    }

    /**
     * @deprecated renamed to {@link #switchLane}, which has the same behavior.
     */
    @Deprecated(forRemoval = true)
    default <T, R> CompletableFuture<R> transition(CompletableFuture<T> future,
                                                   ExecutionMode targetMode,
                                                   Function<T, R> mapper) {
        return switchLane(future, targetMode, mapper);
    }

    TaskHandle<Void> schedule(ExecutionMode mode, Duration delay, Runnable task);

    <T> TaskHandle<T> schedule(ExecutionMode mode, Duration delay, Callable<T> task);

    TaskHandle<Void> scheduleAtFixedRate(ExecutionMode mode, Duration initialDelay, Duration period, Runnable task);

    TaskHandle<Void> scheduleWithFixedDelay(ExecutionMode mode, Duration initialDelay, Duration delay, Runnable task);

    TaskMetrics metrics();

    boolean isClosed();

    void markShuttingDown();

    /**
     * Stops every lane. Statuses of work that had not started complete exceptionally with
     * {@link java.util.concurrent.RejectedExecutionException}; for one-shot work that failure means the task
     * never ran. Periodic statuses complete the same way once they stop. Work already running is interrupted
     * and settles its own status.
     */
    @Override
    void close();
}
