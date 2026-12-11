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
 * <p>
 * Threading: every method may be called from any thread. Callbacks and tasks run on the lane they name:
 * {@link ExecutionMode#SYNC} on the main thread (inline when the caller already is the main thread, so the
 * returned future is complete on return), {@link ExecutionMode#ASYNC} on the bounded pool,
 * {@link ExecutionMode#VIRTUAL} on a virtual thread. Never block one lane waiting for another; chain with
 * {@link #switchLane} or a {@link LaneFlow}.
 * <p>
 * Lifecycle: an executor from a scope belongs to that scope. After the scope closes, {@code submit} and
 * {@code schedule*} return an already-failed handle and {@link #execute} throws
 * {@link java.util.concurrent.RejectedExecutionException}. Work not yet started at close never runs; delayed and
 * periodic tasks are cancelled.
 * <p>
 * Failure: a task that throws completes its future exceptionally; a status that fails with
 * {@code RejectedExecutionException} for one-shot work means the task never ran. Arguments are not null unless
 * stated; a null argument throws {@link NullPointerException}.
 */
public interface EidosExecutor {

    /**
     * Whether the calling thread is the main server thread.
     *
     * @return {@code true} on the main thread
     */
    boolean isMainThread();

    /**
     * Throws unless the calling thread is the main server thread.
     *
     * @param operation name used in the exception message
     * @throws IllegalStateException if the caller is not on the main thread
     */
    default void assertMainThread(String operation) {
        if (!isMainThread()) {
            throw new IllegalStateException(
                    "Operation '" + operation + "' must run on the main server thread (current="
                            + Thread.currentThread().getName() + ")"
            );
        }
    }

    /**
     * Runs {@code task} once on {@code mode}.
     *
     * @param mode lane to run on
     * @param task the work
     * @return a handle whose {@linkplain TaskHandle#status() status} completes when the task has run, or fails
     * with the task's exception; for {@code SYNC} from another thread the task is queued to the main thread
     */
    TaskHandle<Void> submit(ExecutionMode mode, Runnable task);

    /**
     * Runs {@code task} once on {@code mode} and keeps its result.
     *
     * @param mode lane to run on
     * @param task the work
     * @param <T>  result type
     * @return a handle whose status completes with the task's result, or fails with its exception
     */
    <T> TaskHandle<T> submit(ExecutionMode mode, Callable<T> task);

    /**
     * Like {@link #submit(ExecutionMode, Runnable)}, returning only the status future.
     *
     * @param mode lane to run on
     * @param task the work
     * @return the status; completes when the task has run
     */
    default CompletableFuture<Void> run(ExecutionMode mode, Runnable task) {
        return submit(mode, task).status();
    }

    /**
     * Like {@link #submit(ExecutionMode, Callable)}, returning only the status future.
     *
     * @param mode lane to run on
     * @param task the work
     * @param <T>  result type
     * @return the status; completes with the task's result
     */
    default <T> CompletableFuture<T> supply(ExecutionMode mode, Callable<T> task) {
        return submit(mode, task).status();
    }

    /**
     * Runs {@code task} on {@code mode} without a result handle. A failure in the task is reported to the
     * engine's log, not to the caller.
     *
     * @param mode lane to run on
     * @param task the work
     * @throws java.util.concurrent.RejectedExecutionException when this is a scope's executor and the scope is
     *                                                         closed. The shared engine drops the task
     *                                                         silently while it shuts down.
     */
    void execute(ExecutionMode mode, Runnable task);

    /**
     * Starts {@code flow} with {@code input}. See {@link LaneFlow} for lane hand-off, failure and cancellation
     * behavior.
     *
     * @param flow  a prebuilt chain
     * @param input the value given to the first item; may be null if the first item accepts it
     * @param <I>   input type
     * @param <O>   output type
     * @return a handle whose status completes with the last item's value, or fails with the first unhandled
     * failure; cancelling it stops the run before its next item
     */
    <I, O> TaskHandle<O> start(LaneFlow<I, O> flow, I input);

    /**
     * Starts an input-less {@code flow}, typically one created with {@link LaneFlow#supply} or
     * {@link LaneFlow#run}.
     *
     * @param flow a prebuilt chain
     * @param <O>  output type
     * @return as {@link #start(LaneFlow, Object)}
     */
    <O> TaskHandle<O> start(LaneFlow<Void, O> flow);

    /**
     * Runs {@code flow} with {@code input} and no result future; unhandled failures are logged. See
     * {@link LaneFlow#fireOn}. The run cannot be cancelled.
     *
     * @param flow  a prebuilt chain
     * @param input the value given to the first item
     * @param <I>   input type
     */
    <I> void fire(LaneFlow<I, ?> flow, I input);

    /**
     * Runs an input-less {@code flow} with no result future; unhandled failures are logged.
     *
     * @param flow a prebuilt chain
     */
    void fire(LaneFlow<Void, ?> flow);

    /**
     * Runs {@code flow} with {@code input} and no result future; unhandled failures, including rejection by a
     * lane, go to {@code onFailure} on whichever thread ends the run, which must not block.
     *
     * @param flow      a prebuilt chain
     * @param input     the value given to the first item
     * @param onFailure receives the failure, not null
     * @param <I>       input type
     */
    <I> void fire(LaneFlow<I, ?> flow, I input, Consumer<? super Throwable> onFailure);

    /**
     * Starts {@code flow} with the value of {@code source} once it completes, without blocking. A failed or
     * cancelled {@code source} counts as a failure before the first item, so only
     * {@link LaneFlow#exceptionally} items run.
     *
     * @param flow   a prebuilt chain
     * @param source completion that provides the input
     * @param <I>    input type
     * @param <O>    output type
     * @return a handle whose status completes as for {@link #start(LaneFlow, Object)}; cancelling it stops the run before its next item
     */
    <I, O> TaskHandle<O> startAfter(LaneFlow<I, O> flow, CompletionStage<? extends I> source);

    /**
     * One-off lane switch: when {@code source} completes, applies {@code fn} to its value on {@code lane} and
     * completes the returned future with the result. A failed or cancelled {@code source} fails the returned
     * future without running {@code fn}.
     * <p>
     * Builds a single-item {@link LaneFlow} per call. For chains of several lanes, or on hot paths, build a
     * {@link LaneFlow} once and {@link #startAfter start} it instead.
     * <p>
     * Threading: does not block the caller or any lane; {@code fn} runs on {@code lane}.
     *
     * @param source completion that provides the input value
     * @param lane   lane {@code fn} runs on
     * @param fn     transformation of the value
     * @param <T>    input type
     * @param <R>    result type
     * @return a future with {@code fn}'s result
     */
    default <T, R> CompletableFuture<R> switchLane(CompletionStage<T> source,
                                                   ExecutionMode lane,
                                                   Function<? super T, ? extends R> fn) {
        return startAfter(LaneFlow.<T>input().<R>thenApply(lane, fn), source).status();
    }

    /**
     * Runs {@code task} once on {@code mode} after {@code delay}.
     *
     * @param mode  lane to run on
     * @param delay wait before running; {@code SYNC} delays are rounded to whole 50 ms ticks, at least one tick
     * @param task  the work
     * @return a handle; cancelling it before the task starts prevents the run
     */
    TaskHandle<Void> schedule(ExecutionMode mode, Duration delay, Runnable task);

    /**
     * Runs {@code task} once on {@code mode} after {@code delay} and keeps its result.
     *
     * @param mode  lane to run on
     * @param delay wait before running; {@code SYNC} delays are rounded to whole 50 ms ticks, at least one tick
     * @param task  the work
     * @param <T>   result type
     * @return a handle whose status completes with the result
     */
    <T> TaskHandle<T> schedule(ExecutionMode mode, Duration delay, Callable<T> task);

    /**
     * Runs {@code task} repeatedly at a fixed rate until cancelled or the scope closes. A run that is still
     * going when the next is due makes that one skip rather than overlap (non-{@code SYNC} lanes).
     *
     * @param mode         lane to run on
     * @param initialDelay wait before the first run
     * @param period       time between run starts
     * @param task         the work
     * @return a handle; its status stays incomplete while the task repeats and fails with
     * {@code RejectedExecutionException} when the scope or engine closes it
     */
    TaskHandle<Void> scheduleAtFixedRate(ExecutionMode mode, Duration initialDelay, Duration period, Runnable task);

    /**
     * Runs {@code task} repeatedly, waiting {@code delay} between the end of one run and the start of the next,
     * until cancelled or the scope closes. On {@link ExecutionMode#SYNC} this is the same as a fixed rate: the
     * server counts the period in ticks and a main-thread run happens inside a tick, so a slow run delays the
     * tick itself and the next run still comes the same number of ticks later.
     *
     * @param mode         lane to run on
     * @param initialDelay wait before the first run
     * @param delay        time between the end of one run and the start of the next
     * @param task         the work
     * @return a handle; as for {@link #scheduleAtFixedRate}
     */
    TaskHandle<Void> scheduleWithFixedDelay(ExecutionMode mode, Duration initialDelay, Duration delay, Runnable task);

    /**
     * Snapshot of scheduler activity of the shared engine (not of this scope alone).
     *
     * @return the current counters
     */
    TaskMetrics metrics();
}
