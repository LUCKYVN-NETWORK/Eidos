package me.stella.eidos.execution.contract;

import java.time.Duration;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;

/**
 * Abstracts main-thread dispatch so core execution logic stays testable outside a live Bukkit server. Eidos
 * ships one implementation backed by the Bukkit scheduler; plugins that embed the runtime for tests supply their
 * own. Work issued on the main thread runs in place; work from other threads is queued to the main thread and
 * runs in submission order.
 */
public interface SyncDispatcher {

    /**
     * Whether the calling thread is the main server thread.
     *
     * @return {@code true} on the main thread
     */
    boolean isMainThread();

    /**
     * Whether main-thread work is currently accepted.
     *
     * @return {@code false} once shutting down or when the owning plugin is disabled
     */
    boolean isAvailable();

    /**
     * Runs {@code task} on the main thread: in place when the caller is the main thread (the future is complete
     * on return), otherwise queued.
     *
     * @param task the work, not null
     * @return a future that completes after the task ran, fails with its exception, or fails with
     * {@code RejectedExecutionException} if it was refused or dropped at shutdown (the task did not run)
     */
    CompletableFuture<Void> runSync(Runnable task);

    /**
     * Like {@link #runSync(Runnable)} for a task with a result.
     *
     * @param task the work, not null
     * @param <T>  result type
     * @return a future with the result, with the same failure rules
     */
    <T> CompletableFuture<T> callSync(Callable<T> task);

    /**
     * Runs {@code task} on the main thread after {@code delay}, rounded to whole ticks (at least one).
     *
     * @param delay wait before running, not null
     * @param task  the work, not null
     * @return a handle; its status fails with {@code RejectedExecutionException} if the task never ran
     */
    TaskHandle<Void> scheduleSync(Duration delay, Runnable task);

    /**
     * Runs {@code task} on the main thread repeatedly until cancelled.
     *
     * @param initialDelay wait before the first run, not null
     * @param period       time between runs, rounded to whole ticks, not null
     * @param task         the work, not null
     * @return a handle; cancelling it stops the repetition
     */
    TaskHandle<Void> scheduleSyncAtFixedRate(Duration initialDelay, Duration period, Runnable task);
}
