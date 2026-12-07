package me.stella.eidos.data.contract;

import java.util.UUID;

/**
 * Base contract for structured per-entity or per-player data components.
 */
public interface DataComponent {

    ComponentKey<?> key();

    default void onAttach(UUID ownerId) {
    }

    default void onDetach(UUID ownerId) {
    }
}
