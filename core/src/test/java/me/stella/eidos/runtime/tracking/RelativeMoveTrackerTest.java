package me.stella.eidos.runtime.tracking;

import me.stella.eidos.runtime.model.EntityPosition;
import me.stella.eidos.testsupport.FakePlatformBridge;
import org.junit.jupiter.api.Test;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;

/** A viewer gets a move only when its client would show a different position or rotation afterwards. */
class RelativeMoveTrackerTest {

    private final UUID world = UUID.randomUUID();
    private final FakePlatformBridge bridge = new FakePlatformBridge();
    private final RelativeMoveTracker tracker = new RelativeMoveTracker();
    private final UUID viewer = UUID.randomUUID();

    private RelativeMoveTracker.Batch batch(EntityPosition pos) {
        return tracker.begin(bridge, 5, pos, true);
    }

    /** Anchors the viewer and consumes the batch that always syncs first. */
    private void settle(EntityPosition at) {
        tracker.anchor(viewer, at);
        batch(at).packetFor(viewer);
    }

    @Test
    void movementBelowTheEncodingResolutionSendsNothing() {
        EntityPosition at = EntityPosition.of(world, 1.0, 64.0, 1.0);
        settle(at);

        // 1/4096 is the resolution; 0.0001 rounds to the same fixed-point position
        assertNull(batch(EntityPosition.of(world, 1.0001, 64.0, 1.0)).packetFor(viewer));
        assertNull(batch(EntityPosition.of(world, 1.0, 64.0001, 0.9999)).packetFor(viewer));
    }

    @Test
    void subQuantumJitterDoesNotLoseSlowDrift() {
        EntityPosition at = EntityPosition.of(world, 0.0, 64.0, 0.0);
        settle(at);

        // each step is below 1/4096 but the base only advances when a move is sent
        Object sent = null;
        for (int i = 1; i <= 20 && sent == null; i++) {
            sent = batch(EntityPosition.of(world, i * 0.00005, 64.0, 0.0)).packetFor(viewer);
        }
        assertNotNull(sent, "accumulated drift crosses the quantum and is sent");
    }

    @Test
    void rotationOnlyChangeStillSends() {
        EntityPosition at = new EntityPosition(world, 1.0, 64.0, 1.0, 0.0f, 0.0f);
        settle(at);

        Object turn = batch(new EntityPosition(world, 1.0, 64.0, 1.0, 90.0f, 0.0f)).packetFor(viewer);

        assertNotNull(turn);
        // the same rotation again is now already on the client
        assertNull(batch(new EntityPosition(world, 1.0, 64.0, 1.0, 90.0f, 0.0f)).packetFor(viewer));
    }

    @Test
    void rotationBelowOneByteStepSendsNothing() {
        EntityPosition at = new EntityPosition(world, 1.0, 64.0, 1.0, 90.0f, 0.0f);
        settle(at);

        // 360/256 degrees is one rotation byte step
        assertNull(batch(new EntityPosition(world, 1.0, 64.0, 1.0, 90.2f, 0.0f)).packetFor(viewer));
    }

    @Test
    void viewersThatNeedTheSameMoveShareOnePacket() {
        UUID other = UUID.randomUUID();
        EntityPosition at = EntityPosition.of(world, 1.0, 64.0, 1.0);
        tracker.anchor(viewer, at);
        tracker.anchor(other, at);
        batch(at).packetFor(viewer);
        batch(at).packetFor(other);

        RelativeMoveTracker.Batch moves = batch(EntityPosition.of(world, 2.0, 64.0, 1.0));
        assertSame(moves.packetFor(viewer), moves.packetFor(other));
    }
}
