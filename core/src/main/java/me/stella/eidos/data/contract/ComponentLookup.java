package me.stella.eidos.data.contract;

import java.util.Collection;
import java.util.Optional;

/**
 * Read-only view of the registered component keys and providers. Registration goes through
 * {@link me.stella.eidos.api.EidosScope#register} so every key has an owner that releases it.
 * <p>
 * Threading: all methods are safe from any thread. Results reflect the registry at the time of the call; a key
 * disappears when the scope that registered it closes.
 */
public interface ComponentLookup {

    /**
     * Finds a key by id.
     *
     * @param id the component id; {@code null} finds nothing
     * @return the key, or empty if none is registered under that id
     */
    Optional<ComponentKey<?>> findById(String id);

    /**
     * Finds the key registered for a component class.
     *
     * @param type the component class; {@code null} finds nothing
     * @param <T>  the component type
     * @return the key, or empty if none is registered for that class
     */
    <T extends DataComponent> Optional<ComponentKey<T>> findByType(Class<T> type);

    /**
     * Finds the provider registered for a key.
     *
     * @param key the key; {@code null} finds nothing
     * @param <T> the component type
     * @return the provider, or empty if none is registered
     */
    <T extends DataComponent> Optional<ComponentProvider<T>> providerFor(ComponentKey<T> key);

    /**
     * Snapshot of the registered keys.
     *
     * @return an immutable copy; later registrations do not appear in it
     */
    Collection<ComponentKey<?>> keys();

    /**
     * Number of registered keys.
     *
     * @return the count
     */
    int size();
}
