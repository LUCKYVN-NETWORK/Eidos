package me.stella.eidos.data.contract;

/**
 * Declares thread ownership requirements for a {@link DataComponent}.
 */
public enum ThreadPolicy {
    /** Must only be read or mutated on the main server thread. */
    MAIN_ONLY,
    /** Safe for concurrent access under component/record synchronization. */
    CONCURRENT
}
