package me.stella.eidos.execution.contract;

import java.util.concurrent.CompletableFuture;

/**
 * Handle to a submitted or scheduled task.
 */
public interface TaskHandle<T> {

    TaskHandle<Void> NO_OP = completed(CompletableFuture.completedFuture(null));

    boolean cancel(boolean mayInterruptIfRunning);

    default boolean cancel() {
        return cancel(false);
    }

    CompletableFuture<T> status();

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
