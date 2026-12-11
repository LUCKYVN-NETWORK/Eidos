package me.stella.eidos.data.contract;

/**
 * Declares thread ownership requirements for a {@link DataComponent}. The value is stored with the
 * {@link ComponentKey}; Eidos does not enforce it.
 */
public enum ThreadPolicy {
    /** Must only be read or mutated on the main server thread. */
    MAIN_ONLY,
    /** Safe for concurrent access under component/record synchronization. */
    CONCURRENT
}
