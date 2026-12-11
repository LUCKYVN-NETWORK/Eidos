package me.stella.eidos.data.contract;

import java.util.UUID;

/**
 * Base contract for structured per-entity or per-player data components.
 * <p>
 * The data layer only registers definitions ({@link ComponentKey}) and providers ({@link ComponentProvider}).
 * Eidos does not create component instances, and does not call {@link #onAttach} or {@link #onDetach}.
 */
public interface DataComponent {

    /**
     * The key this component is registered under.
     *
     * @return the key, not null
     */
    ComponentKey<?> key();

    /**
     * Hook for the code that attaches the component to an owner; Eidos does not call it.
     *
     * @param ownerId id of the owner the component was attached to
     */
    default void onAttach(UUID ownerId) {
    }

    /**
     * Hook for the code that detaches the component from an owner; Eidos does not call it.
     *
     * @param ownerId id of the owner the component was detached from
     */
    default void onDetach(UUID ownerId) {
    }
}
