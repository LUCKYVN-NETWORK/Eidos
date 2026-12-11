package me.stella.eidos.performance;

import me.stella.eidos.api.ScopeId;
import me.stella.eidos.execution.contract.ExecutionMode;
import me.stella.eidos.execution.engine.ResilientExecutionEngine;
import me.stella.eidos.platform.bridge.ClientProtocolGate;
import me.stella.eidos.platform.network.PacketFrameCoordinator;
import me.stella.eidos.platform.spatial.PlayerSnapshot;
import me.stella.eidos.platform.spatial.PlayerSpatialIndex;
import me.stella.eidos.runtime.entity.VirtualArmorStandEntity;
import me.stella.eidos.runtime.model.ArmorStandState;
import me.stella.eidos.runtime.model.EntityPosition;
import me.stella.eidos.runtime.tracking.VirtualEntityManager;
import me.stella.eidos.testsupport.FakePlatformBridge;
import me.stella.eidos.testsupport.FakeSyncDispatcher;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Re-applying a state that equals the current one is a no-op: it must not mark the entity dirty, so the calling
 * thread pays only the comparison and no flush or packet follows. Covers 200 entities x 20 viewers.
 */
class EqualStateUpdateBenchmarkTest {

    private static final int ENTITIES = 200;
    private static final int VIEWERS = 20;
    private static final int ROUNDS = 25;

    private FakeSyncDispatcher sync;
    private ResilientExecutionEngine engine;
    private FakePlatformBridge bridge;
    private PlayerSpatialIndex spatialIndex;
    private PacketFrameCoordinator frames;
    private VirtualEntityManager manager;
    private final UUID world = UUID.randomUUID();
    private final List<UUID> viewers = new ArrayList<>();
    private final List<VirtualArmorStandEntity> stands = new ArrayList<>();

    @BeforeEach
    void setUp() {
        Logger log = Logger.getLogger("EqualStateUpdateBenchmarkTest");
        sync = new FakeSyncDispatcher();
        engine = new ResilientExecutionEngine(log, sync, 8);
        bridge = new FakePlatformBridge();
        spatialIndex = new PlayerSpatialIndex(bridge, engine, log);
        frames = new PacketFrameCoordinator(bridge, engine, spatialIndex, log);
        manager = new VirtualEntityManager(bridge, engine, spatialIndex, frames, new ClientProtocolGate(),
                50, ExecutionMode.VIRTUAL);
        manager.enableTickAlignedDrains();
        Map<UUID, PlayerSnapshot> snapshot = new HashMap<>();
        java.util.Random random = new java.util.Random(42);
        for (int i = 0; i < VIEWERS; i++) {
            UUID v = UUID.randomUUID();
            viewers.add(v);
            snapshot.put(v, new PlayerSnapshot(v, world, random.nextDouble() * 16 - 8, 64, random.nextDouble() * 16 - 8,
                    bridge.createHandle(v)));
        }
        spatialIndex.setSnapshot(snapshot);
        for (int i = 0; i < ENTITIES; i++) {
            double angle = i * 0.37;
            stands.add(manager.createArmorStand(ScopeId.RUNTIME, 
                    EntityPosition.of(world, Math.cos(angle) * (4 + i % 9), 64, Math.sin(angle) * (4 + i % 9)),
                    ArmorStandState.builder().headPose(1, 2, 3).passengers(7, 8).build()));
        }
    }

    @AfterEach
    void tearDown() {
        manager.despawnAll();
        frames.clearAllPipelines();
        spatialIndex.shutdown();
        engine.close();
        sync.close();
    }

    private void settle() throws InterruptedException {
        int last = -1;
        long stableSince = System.nanoTime();
        long deadline = System.nanoTime() + 10_000_000_000L;
        while (System.nanoTime() < deadline) {
            int now = bridge.deliveries().size();
            if (now != last) {
                last = now;
                stableSince = System.nanoTime();
            } else if (System.nanoTime() - stableSince > 400_000_000L) {
                return;
            }
            Thread.sleep(10);
        }
        throw new AssertionError("output never settled");
    }

    @Test
    void equalStateValueSemantics() {
        ArmorStandState a = ArmorStandState.builder().headPose(1, 2, 3).passengers(7, 8).build();
        ArmorStandState b = ArmorStandState.builder().headPose(1, 2, 3).passengers(7, 8).build();
        assertNotSame(a, b);
        assertEquals(a, b);
        assertEquals(a.hashCode(), b.hashCode());
        assertTrue(!a.equals(a.toBuilder().headPose(1, 2, 4).build()));
        assertTrue(!a.equals(a.toBuilder().passengers(7).build()));
    }

    @Test
    void equalNewStateCostsNoDirtyMarkAndNoPackets() throws Exception {
        sync.runSync(() -> {
            for (VirtualArmorStandEntity stand : stands) {
                viewers.forEach(stand::addViewer);
            }
        }).join();
        manager.onTickEnd();
        settle();
        bridge.clearDeliveries();

        long[] nanos = new long[ROUNDS];
        for (int r = 0; r < ROUNDS; r++) {
            List<ArmorStandState> equalCopies = new ArrayList<>(ENTITIES);
            for (VirtualArmorStandEntity stand : stands) {
                equalCopies.add(stand.state().toBuilder().build());
            }
            long start = System.nanoTime();
            sync.runSync(() -> {
                for (int i = 0; i < ENTITIES; i++) {
                    stands.get(i).setState(equalCopies.get(i));
                }
            }).join();
            nanos[r] = System.nanoTime() - start;
            manager.onTickEnd();
        }
        settle();
        Arrays.sort(nanos);
        System.out.printf("[EqualState] setState(equal new) x%d entities, %d viewers: median %.1f us/tick, "
                        + "deliveries %d%n", ENTITIES, VIEWERS, nanos[ROUNDS / 2] / 1_000.0, bridge.deliveries().size());
        assertEquals(0, bridge.deliveries().size(), "equal state sends nothing");
    }
}
