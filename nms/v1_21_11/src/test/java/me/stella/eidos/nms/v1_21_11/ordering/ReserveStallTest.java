package me.stella.eidos.nms.v1_21_11.ordering;

import me.stella.eidos.nms.v1_21_11.testsupport.ServerLibs;
import me.stella.eidos.runtime.entity.VirtualArmorStandEntity;
import me.stella.eidos.runtime.model.ArmorStandState;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * A plugin holds a frame open that already recorded an op for a viewer. Delivery is ordered when a frame closes,
 * not when it records, so the viewer's other traffic (an unrelated entity flushed by the shared drain) must not
 * wait for the held frame.
 */
class ReserveStallTest {

    /** Longest acceptable wait: one drain interval plus scheduling slack, far below the hold times. */
    static final long MAX_DELAY_MILLIS = 50L;

    @BeforeAll
    static void requireServerLibraries() {
        ServerLibs.assumeAvailable();
    }

    static long delayMillis(long holdMillis) throws Exception {
        try (SimWorld w = new SimWorld()) {
            UUID v = w.viewer();
            VirtualArmorStandEntity held = w.entity(3, 64, 0, ArmorStandState.DEFAULT, v);
            VirtualArmorStandEntity other = w.entity(9, 64, 0, ArmorStandState.DEFAULT, v);
            OrderingScenarios.framed(w, () -> {
                held.setPositionFast(w.at(3.2, 64, 0));
                other.setPositionFast(w.at(9.2, 64, 0));
            });
            w.quiesce();
            OrderingScenarios.Held plugin = new OrderingScenarios.Held(w, () -> held.setPositionFast(w.at(4.2, 64, 0)))
                    .awaitRecorded();
            Thread.sleep(20);
            long t0 = System.nanoTime();
            other.setPositionFast(w.at(10.2, 64, 0)); // unframed: leaves with the shared drain
            Thread releaser = new Thread(() -> {
                try {
                    Thread.sleep(holdMillis);
                    plugin.close();
                } catch (InterruptedException ignored) {
                    Thread.currentThread().interrupt();
                }
            });
            releaser.start();
            long deadline = t0 + 8_000_000_000L;
            while (System.nanoTime() < deadline) {
                var pos = w.clients.get(v).position(other.entityId());
                if (pos != null && Math.abs(pos.x - 10.2) < 1.0e-3) {
                    break;
                }
                Thread.sleep(1);
            }
            long delay = (System.nanoTime() - t0) / 1_000_000L;
            releaser.join();
            w.quiesce();
            return delay;
        }
    }

    @Test
    void heldFrameDoesNotDelayOtherTraffic() throws Exception {
        long tick = delayMillis(50);
        long second = delayMillis(1000);
        OrderingReproductionTest.record("ordering-stall.txt", List.of(String.format(
                "STALL hold50ms->otherTrafficDelayMs=%d hold1000ms->otherTrafficDelayMs=%d", tick, second)));
        assertTrue(second <= MAX_DELAY_MILLIS, "other traffic waited " + second + " ms behind a frame held for 1000 ms");
        assertTrue(tick <= MAX_DELAY_MILLIS, "other traffic waited " + tick + " ms behind a frame held for 50 ms");
    }
}
