package me.stella.eidos.data.contract;

import java.util.UUID;
import java.util.concurrent.CompletableFuture;

/**
 * Extensible provider SPI for loading and persisting a {@link DataComponent}.
 */
public interface ComponentProvider<T extends DataComponent> {

    ComponentKey<T> key();

    CompletableFuture<T> load(UUID ownerId);

    CompletableFuture<Void> save(UUID ownerId, T component);
}
