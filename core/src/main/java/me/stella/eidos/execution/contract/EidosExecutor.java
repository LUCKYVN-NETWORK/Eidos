package me.stella.eidos.execution.contract;

import me.stella.eidos.execution.flow.LaneFlow;

import java.time.Duration;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.function.Consumer;
import java.util.function.Function;

/**
 * Execution contract handed to plugins, parameterized by {@link ExecutionMode}. Every method names the lane its
 * work runs on. Plugins obtain it from {@code EidosScope#executor()}, which owns what it runs; engine lifecycle
 * lives on {@link EngineExecutor} and is not reachable through this type.
 */
public interface EidosExecutor {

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

    /**
     * Runs {@code task} on {@code mode} without a result handle. A failure in the task is reported to the
     * engine's log, not to the caller.
     *
     * @throws java.util.concurrent.RejectedExecutionException when this is a scope's executor and the scope is
     *                                                         closed. The shared engine drops the task
     *                                                         silently while it shuts down.
     */
    void execute(ExecutionMode mode, Runnable task);

    /**
     * Starts {@code flow} with {@code input}. See {@link LaneFlow} for lane hand-off, failure and cancellation
     * behavior.
     */
    <I, O> TaskHandle<O> start(LaneFlow<I, O> flow, I input);

    /**
     * Starts an input-less {@code flow}, typically one created with {@link LaneFlow#supply} or
     * {@link LaneFlow#run}.
     */
    <O> TaskHandle<O> start(LaneFlow<Void, O> flow);

    /**
     * Runs {@code flow} with {@code input} and no result future; unhandled failures are logged. See
     * {@link LaneFlow#fireOn}.
     */
    <I> void fire(LaneFlow<I, ?> flow, I input);

    /** Runs an input-less {@code flow} with no result future; unhandled failures are logged. */
    void fire(LaneFlow<Void, ?> flow);

    /**
     * Runs {@code flow} with {@code input} and no result future; unhandled failures, including rejection by a
     * lane, go to {@code onFailure} on whichever thread ends the run.
     */
    <I> void fire(LaneFlow<I, ?> flow, I input, Consumer<? super Throwable> onFailure);

    /**
     * Starts {@code flow} with the value of {@code source} once it completes, without blocking.
     */
    <I, O> TaskHandle<O> startAfter(LaneFlow<I, O> flow, CompletionStage<? extends I> source);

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
        return startAfter(LaneFlow.<T>input().<R>thenApply(lane, fn), source).status();
    }

    TaskHandle<Void> schedule(ExecutionMode mode, Duration delay, Runnable task);

    <T> TaskHandle<T> schedule(ExecutionMode mode, Duration delay, Callable<T> task);

    TaskHandle<Void> scheduleAtFixedRate(ExecutionMode mode, Duration initialDelay, Duration period, Runnable task);

    TaskHandle<Void> scheduleWithFixedDelay(ExecutionMode mode, Duration initialDelay, Duration delay, Runnable task);

    TaskMetrics metrics();
}
