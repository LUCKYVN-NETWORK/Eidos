package me.stella.eidos.execution.contract;

/**
 * Execution lane selector for Eidos subsystems.
 */
public enum ExecutionMode {
    /** Main Bukkit/Paper server thread. */
    SYNC,
    /** Bounded platform-thread pool for CPU-bound asynchronous work. */
    ASYNC,
    /** Java 21 virtual threads for I/O, spatial filtering, and packet assembly/dispatch. */
    VIRTUAL
}
