package me.stella.eidos.data.contract;

import java.util.Objects;

/**
 * Strongly-typed identifier for a registered {@link DataComponent}.
 */
public record ComponentKey<T extends DataComponent>(String id, Class<T> type, ThreadPolicy threadPolicy) {

    public ComponentKey {
        if (id == null || id.isBlank()) {
            throw new IllegalArgumentException("ComponentKey id cannot be blank");
        }
        Objects.requireNonNull(type, "type cannot be null");
        Objects.requireNonNull(threadPolicy, "threadPolicy cannot be null");
    }

    public static <T extends DataComponent> ComponentKey<T> of(String id, Class<T> type, ThreadPolicy policy) {
        return new ComponentKey<>(id, type, policy);
    }
}
