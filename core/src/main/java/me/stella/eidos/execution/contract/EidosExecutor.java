package me.stella.eidos.execution.contract;

import java.time.Duration;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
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
     * Explicitly transitions the completion of {@code future} onto {@code targetMode}.
     */
    default <T, R> CompletableFuture<R> transition(CompletableFuture<T> future,
                                                   ExecutionMode targetMode,
                                                   Function<T, R> mapper) {
        return future.thenCompose(value -> supply(targetMode, () -> mapper.apply(value)));
    }

    TaskHandle<Void> schedule(ExecutionMode mode, Duration delay, Runnable task);

    <T> TaskHandle<T> schedule(ExecutionMode mode, Duration delay, Callable<T> task);

    TaskHandle<Void> scheduleAtFixedRate(ExecutionMode mode, Duration initialDelay, Duration period, Runnable task);

    TaskHandle<Void> scheduleWithFixedDelay(ExecutionMode mode, Duration initialDelay, Duration delay, Runnable task);

    TaskMetrics metrics();

    boolean isClosed();

    void markShuttingDown();

    @Override
    void close();
}
