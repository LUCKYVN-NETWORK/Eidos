package me.stella.eidos.execution.contract;

import java.util.concurrent.CompletableFuture;

/**
 * Handle to a submitted or scheduled task: its status future and a way to cancel it.
 *
 * @param <T> the task's result type
 */
public interface TaskHandle<T> {

    /** A handle to nothing: already complete with {@code null} and not cancellable. */
    TaskHandle<Void> NO_OP = completed(CompletableFuture.completedFuture(null));

    /**
     * Tries to cancel the task. A task that has not started will not run; a periodic task stops repeating.
     * <p>
     * Threading: any thread.
     *
     * @param mayInterruptIfRunning whether a running task's thread may be interrupted
     * @return {@code true} if the cancellation took effect; {@code false} if the task already finished or
     * cannot be cancelled
     */
    boolean cancel(boolean mayInterruptIfRunning);

    /**
     * Cancels without interrupting a running task; shorthand for {@code cancel(false)}.
     *
     * @return as {@link #cancel(boolean)}
     */
    default boolean cancel() {
        return cancel(false);
    }

    /**
     * The task's outcome.
     *
     * @return a future that completes with the result, fails with the task's exception, or is cancelled. For
     * one-shot work a {@code RejectedExecutionException} failure means the task never ran. Periodic tasks
     * complete it only when they stop.
     */
    CompletableFuture<T> status();

    /**
     * Wraps an existing future in a handle that cannot cancel anything.
     *
     * @param status the future to expose, not null
     * @param <T>    result type
     * @return a handle whose {@link #cancel(boolean)} always returns {@code false}
     */
    static <T> TaskHandle<T> completed(CompletableFuture<T> status) {
        return new TaskHandle<>() {
            @Override
            public boolean cancel(boolean mayInterruptIfRunning) {
                return false;
            }

            @Override
            public CompletableFuture<T> status() {
                return status;
            }
        };
    }
}
