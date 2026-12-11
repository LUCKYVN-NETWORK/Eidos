package me.stella.eidos.data.contract;

import java.util.Collection;
import java.util.Optional;

/**
 * Read-only view of the registered component keys and providers. Registration goes through
 * {@link me.stella.eidos.api.EidosScope#register} so every key has an owner that releases it.
 */
public interface ComponentLookup {

    Optional<ComponentKey<?>> findById(String id);

    <T extends DataComponent> Optional<ComponentKey<T>> findByType(Class<T> type);

    <T extends DataComponent> Optional<ComponentProvider<T>> providerFor(ComponentKey<T> key);

    /** Snapshot of the registered keys. */
    Collection<ComponentKey<?>> keys();

    int size();
}
