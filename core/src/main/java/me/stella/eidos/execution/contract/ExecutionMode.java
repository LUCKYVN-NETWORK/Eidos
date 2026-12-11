package me.stella.eidos.execution.contract;

/**
 * Execution lane selector. Pick the lane by what the work touches: Bukkit API and world state belong on
 * {@link #SYNC}; everything else belongs off the main thread.
 */
public enum ExecutionMode {
    /**
     * Main Bukkit/Paper server thread. Work submitted from the main thread runs inline; from any other thread
     * it is queued and runs on a later tick. Not available while the plugin is disabled or Eidos shuts down:
     * pending work then fails with {@code RejectedExecutionException}.
     */
    SYNC,
    /** Bounded platform-thread pool for CPU-bound asynchronous work. Do not block on {@link #SYNC} from here. */
    ASYNC,
    /** Java 21 virtual threads for I/O, spatial filtering, and packet assembly/dispatch. */
    VIRTUAL
}
