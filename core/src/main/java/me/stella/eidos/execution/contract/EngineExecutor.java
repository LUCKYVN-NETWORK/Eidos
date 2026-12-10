package me.stella.eidos.execution.contract;

import me.stella.eidos.execution.flow.LaneFlow;
import org.jetbrains.annotations.ApiStatus;

import java.util.Objects;
import java.util.concurrent.CompletionStage;
import java.util.function.Consumer;

/**
 * Engine side of {@link EidosExecutor}: lifecycle and the lane hand-off primitives used by Eidos itself. Plugins
 * never receive this type; they get an {@link EidosExecutor} from {@code EidosScope#executor()}.
 */
@ApiStatus.Internal
public interface EngineExecutor extends EidosExecutor, AutoCloseable {

    @Override
    default <I, O> TaskHandle<O> start(LaneFlow<I, O> flow, I input) {
        return flow.startOn(this, input);
    }

    @Override
    default <O> TaskHandle<O> start(LaneFlow<Void, O> flow) {
        return flow.startOn(this, null);
    }

    @Override
    default <I> void fire(LaneFlow<I, ?> flow, I input) {
        flow.fireOn(this, input, null);
    }

    @Override
    default void fire(LaneFlow<Void, ?> flow) {
        flow.fireOn(this, null, null);
    }

    @Override
    default <I> void fire(LaneFlow<I, ?> flow, I input, Consumer<? super Throwable> onFailure) {
        flow.fireOn(this, input, Objects.requireNonNull(onFailure, "onFailure"));
    }

    @Override
    default <I, O> TaskHandle<O> startAfter(LaneFlow<I, O> flow, CompletionStage<? extends I> source) {
        return flow.startAfter(this, source);
    }

    /**
     * Hands {@code task} to {@code mode} as-is, without class loader propagation, and reports whether the lane
     * accepted it. Returns {@code false} when the engine is closed or shutting down, the lane rejects the task,
     * or the main thread is unavailable for {@code SYNC}. The task must not throw: a {@code SYNC} task run in
     * place on the main thread that throws is also reported as not accepted.
     * <p>
     * An accepted task can still be dropped unrun if the engine closes while it is queued; implement
     * {@link AbandonableTask} to be told.
     */
    boolean tryExecute(ExecutionMode mode, Runnable task);

    /** Receives failures nobody else handles, such as from {@link #fire} runs. Implementations log them. */
    void reportUnhandled(String source, Throwable failure);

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
