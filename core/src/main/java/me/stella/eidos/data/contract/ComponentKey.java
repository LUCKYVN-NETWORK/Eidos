package me.stella.eidos.data.contract;

import java.util.Objects;

/**
 * Strongly-typed identifier for a registered {@link DataComponent}: a unique string id, the component class
 * and its {@link ThreadPolicy}. Register it with {@code EidosScope#register}.
 *
 * @param id           unique id, not null or blank
 * @param type         the component class; at most one key may be registered per class
 * @param threadPolicy declared thread ownership of the component; informational, Eidos does not enforce it
 * @param <T>          the component type
 */
public record ComponentKey<T extends DataComponent>(String id, Class<T> type, ThreadPolicy threadPolicy) {

    /**
     * @throws IllegalArgumentException if {@code id} is null or blank
     * @throws NullPointerException     if {@code type} or {@code threadPolicy} is null
     */
    public ComponentKey {
        if (id == null || id.isBlank()) {
            throw new IllegalArgumentException("ComponentKey id cannot be blank");
        }
        Objects.requireNonNull(type, "type cannot be null");
        Objects.requireNonNull(threadPolicy, "threadPolicy cannot be null");
    }

    /**
     * Creates a key.
     *
     * @param id     unique id, not null or blank
     * @param type   the component class, not null
     * @param policy declared thread ownership, not null
     * @param <T>    the component type
     * @return the key
     * @throws IllegalArgumentException if {@code id} is null or blank
     * @throws NullPointerException     if {@code type} or {@code policy} is null
     */
    public static <T extends DataComponent> ComponentKey<T> of(String id, Class<T> type, ThreadPolicy policy) {
        return new ComponentKey<>(id, type, policy);
    }
}
