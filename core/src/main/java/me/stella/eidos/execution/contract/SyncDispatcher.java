package me.stella.eidos.execution.contract;

import java.time.Duration;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;

/**
 * Abstracts main-thread dispatch so core execution logic stays testable outside a live Bukkit server.
 */
public interface SyncDispatcher {

    boolean isMainThread();

    boolean isAvailable();

    CompletableFuture<Void> runSync(Runnable task);

    <T> CompletableFuture<T> callSync(Callable<T> task);

    TaskHandle<Void> scheduleSync(Duration delay, Runnable task);

    TaskHandle<Void> scheduleSyncAtFixedRate(Duration initialDelay, Duration period, Runnable task);
}
