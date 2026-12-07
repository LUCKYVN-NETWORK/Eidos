package me.stella.eidos.effects.contract;

import java.util.concurrent.CompletableFuture;

/**
 * Extensible contract for packet-based effect dispatchers.
 */
public interface EffectDispatcher<T> {

    CompletableFuture<Integer> dispatch(EffectTarget target, T request);

    void shutdown();
}
