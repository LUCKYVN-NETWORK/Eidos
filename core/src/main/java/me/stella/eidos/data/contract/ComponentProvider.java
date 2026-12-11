package me.stella.eidos.data.contract;

import java.util.UUID;
import java.util.concurrent.CompletableFuture;

/**
 * Extensible provider SPI for loading and persisting a {@link DataComponent}.
 * <p>
 * Eidos only stores a registered provider and hands it back from {@link ComponentLookup#providerFor}. It does not
 * call {@link #load} or {@link #save} itself, and it does not persist anything. A plugin that wants persistence
 * calls the provider it registered.
 *
 * @param <T> the component type
 */
public interface ComponentProvider<T extends DataComponent> {

    /**
     * The key this provider serves.
     *
     * @return the key, not null
     */
    ComponentKey<T> key();

    /**
     * Loads the component of {@code ownerId}. Implementations choose the thread and storage.
     *
     * @param ownerId id of the player or entity the component belongs to
     * @return a future with the loaded component
     */
    CompletableFuture<T> load(UUID ownerId);

    /**
     * Saves the component of {@code ownerId}. Implementations choose the thread and storage.
     *
     * @param ownerId   id of the player or entity the component belongs to
     * @param component the component to save
     * @return a future that completes when the component has been saved
     */
    CompletableFuture<Void> save(UUID ownerId, T component);
}
