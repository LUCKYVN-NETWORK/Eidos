package me.stella.eidos.runtime.entity;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ViewerDeliveryStateTest {

    private static ViewerDeliveryState spawned() {
        ViewerDeliveryState state = new ViewerDeliveryState();
        long gen = state.beginIncarnation();
        state.spawnDelivered(gen);
        return state;
    }

    @Test
    void inOrderUpdatesPassUntouched() {
        ViewerDeliveryState state = spawned();
        assertEquals(0, state.admit(1, state.nextMoveSeq(), state.nextMetaSeq(), true));
        assertEquals(0, state.admit(1, state.nextMoveSeq(), 0L, true));
    }

    @Test
    void staleMoveIsDropped() {
        ViewerDeliveryState state = spawned();
        long first = state.nextMoveSeq();
        long second = state.nextMoveSeq();
        assertEquals(ViewerDeliveryState.SYNC_MOVE, state.admit(1, second, 0L, true));
        assertEquals(ViewerDeliveryState.DROP_MOVE, state.admit(1, first, 0L, true));
    }

    @Test
    void deltaThatLostItsPredecessorIsReplacedAbsoluteMovesAreNot() {
        ViewerDeliveryState state = spawned();
        state.nextMoveSeq();
        long second = state.nextMoveSeq();
        state.nextMoveSeq();
        long fourth = state.nextMoveSeq();
        assertEquals(ViewerDeliveryState.SYNC_MOVE, state.admit(1, second, 0L, true));
        assertEquals(0, state.admit(1, fourth, 0L, false), "an absolute position needs no predecessor");
    }

    @Test
    void updateFromAnOlderGenerationIsDroppedOnceTheNewSpawnWasDelivered() {
        ViewerDeliveryState state = spawned();
        long oldMove = state.nextMoveSeq();
        long oldMeta = state.nextMetaSeq();
        long next = state.beginIncarnation();
        assertEquals(2L, next);
        assertEquals(0, state.admit(1, oldMove, oldMeta, true) & ViewerDeliveryState.STALE_GENERATION,
                "the respawn has not been delivered yet, so the old update is still in order");
        state = spawned();
        long gen1Move = state.nextMoveSeq();
        long gen2 = state.beginIncarnation();
        state.spawnDelivered(gen2);
        int verdict = state.admit(1, gen1Move, 0L, true);
        assertTrue((verdict & ViewerDeliveryState.STALE_GENERATION) != 0);
        assertTrue((verdict & ViewerDeliveryState.DROP_MOVE) != 0);
    }

    @Test
    void sequencesRestartWithEachGenerationButGenerationNeverResets() {
        ViewerDeliveryState state = spawned();
        state.nextMoveSeq();
        state.nextMoveSeq();
        long gen = state.beginIncarnation();
        assertEquals(2L, gen);
        assertEquals(1L, state.nextMoveSeq());
        assertEquals(3L, state.beginIncarnation());
    }

    @Test
    void olderMetadataIsFlaggedForResend() {
        ViewerDeliveryState state = spawned();
        long older = state.nextMetaSeq();
        long newer = state.nextMetaSeq();
        assertEquals(0, state.admit(1, 0L, newer, false));
        assertEquals(ViewerDeliveryState.DROP_METADATA, state.admit(1, 0L, older, false));
    }
}
