package me.stella.eidos.platform;

import me.stella.eidos.execution.engine.ResilientExecutionEngine;
import me.stella.eidos.platform.network.PacketFrame;
import me.stella.eidos.platform.network.PacketFrameCoordinator;
import me.stella.eidos.platform.network.PacketPriority;
import me.stella.eidos.platform.spatial.PlayerSnapshot;
import me.stella.eidos.platform.spatial.PlayerSpatialIndex;
import me.stella.eidos.testsupport.FakePlatformBridge;
import me.stella.eidos.testsupport.FakeSyncDispatcher;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.BooleanSupplier;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

/** Remove ops inside a packet frame: adjacent ones merge per viewer, order is kept, identical runs share a packet. */
class FrameRemoveMergeTest {

    private FakeSyncDispatcher sync;
    private ResilientExecutionEngine engine;
    private FakePlatformBridge bridge;
    private PlayerSpatialIndex spatialIndex;
    private PacketFrameCoordinator coordinator;

    @BeforeEach
    void setUp() {
        Logger log = Logger.getLogger("FrameRemoveMergeTest");
        sync = new FakeSyncDispatcher();
        engine = new ResilientExecutionEngine(log, sync, 4);
        bridge = new FakePlatformBridge();
        spatialIndex = new PlayerSpatialIndex(bridge, engine, log);
        coordinator = new PacketFrameCoordinator(bridge, engine, spatialIndex, log);
    }

    @AfterEach
    void tearDown() {
        coordinator.clearAllPipelines();
        spatialIndex.shutdown();
        engine.close();
        sync.close();
    }

    private List<UUID> viewers(int count) {
        UUID world = UUID.randomUUID();
        List<UUID> ids = new ArrayList<>();
        Map<UUID, PlayerSnapshot> map = new HashMap<>();
        for (int i = 0; i < count; i++) {
            UUID id = UUID.randomUUID();
            ids.add(id);
            map.put(id, new PlayerSnapshot(id, world, 0, 64, 0, bridge.createHandle(id)));
        }
        spatialIndex.setSnapshot(map);
        return ids;
    }

    private static FakePlatformBridge.PacketRecord spawn(int id) {
        return new FakePlatformBridge.PacketRecord("SPAWN", id, "s" + id);
    }

    private void awaitSends(long sends) throws InterruptedException {
        await(() -> coordinator.deliveredSends() >= sends);
    }

    private static void await(BooleanSupplier condition) throws InterruptedException {
        long deadline = System.nanoTime() + 5_000_000_000L;
        while (!condition.getAsBoolean()) {
            if (System.nanoTime() > deadline) {
                fail("condition not met in time");
            }
            Thread.sleep(5);
        }
    }

    /** Kind and ids of each packet, in delivery order. */
    private List<String> trace(UUID viewer) {
        List<String> out = new ArrayList<>();
        for (FakePlatformBridge.PacketRecord p : bridge.flattenedPacketsFor(viewer)) {
            if (p.kind().equals("REMOVE")) {
                StringBuilder sb = new StringBuilder("REMOVE");
                for (int id : (int[]) p.detail()) {
                    sb.append(' ').append(id);
                }
                out.add(sb.toString());
            } else {
                out.add(p.kind() + " " + p.entityId());
            }
        }
        return out;
    }

    @Test
    void removeSpawnRemoveStaysThreePacketsInOrder() throws Exception {
        UUID viewer = viewers(1).get(0);
        try (PacketFrame frame = coordinator.openFrame()) {
            coordinator.addOrderedRemoves(List.of(viewer), () -> new int[]{1});
            coordinator.addOrdered(List.of(viewer), PacketPriority.CRITICAL, () -> List.of(spawn(2)));
            coordinator.addOrderedRemoves(List.of(viewer), () -> new int[]{3});
        }
        awaitSends(1);
        assertEquals(List.of("REMOVE 1", "SPAWN 2", "REMOVE 3"), trace(viewer));
        assertEquals(1, bridge.packetsFor(viewer).size(), "one send per viewer per frame");
    }

    @Test
    void spawnThenRemoveKeepsSpawnFirst() throws Exception {
        UUID viewer = viewers(1).get(0);
        try (PacketFrame frame = coordinator.openFrame()) {
            coordinator.addOrdered(List.of(viewer), PacketPriority.CRITICAL, () -> List.of(spawn(7)));
            coordinator.addOrderedRemoves(List.of(viewer), () -> new int[]{7});
        }
        awaitSends(1);
        assertEquals(List.of("SPAWN 7", "REMOVE 7"), trace(viewer));
    }

    @Test
    void adjacentRemovesMergeAndDuplicatesAreDropped() throws Exception {
        UUID viewer = viewers(1).get(0);
        try (PacketFrame frame = coordinator.openFrame()) {
            coordinator.addOrderedRemoves(List.of(viewer), () -> new int[]{5});
            coordinator.addOrderedRemoves(List.of(viewer), () -> new int[]{4, 5});
            coordinator.addOrderedRemoves(List.of(viewer), () -> new int[]{4});
        }
        awaitSends(1);
        assertEquals(List.of("REMOVE 4 5"), trace(viewer));
    }

    @Test
    void emptyResultEmitsNothingAndDoesNotSplitARun() throws Exception {
        UUID viewer = viewers(1).get(0);
        try (PacketFrame frame = coordinator.openFrame()) {
            coordinator.addOrderedRemoves(List.of(viewer), () -> new int[]{1});
            coordinator.addOrderedRemoves(List.of(viewer), () -> new int[0]);
            coordinator.addOrderedRemoves(List.of(viewer), () -> null);
            coordinator.addOrderedRemoves(List.of(viewer), () -> new int[]{2});
        }
        awaitSends(1);
        assertEquals(List.of("REMOVE 1 2"), trace(viewer));
    }

    @Test
    void onlyEmptyRemovesDeliverNothing() throws Exception {
        UUID viewer = viewers(1).get(0);
        try (PacketFrame frame = coordinator.openFrame()) {
            coordinator.addOrderedRemoves(List.of(viewer), () -> new int[0]);
        }
        Thread.sleep(150);
        assertTrue(bridge.packetsFor(viewer).isEmpty());
        assertEquals(0, coordinator.deliveredSends());
    }

    @Test
    void anotherViewersPacketsDoNotSplitARun() throws Exception {
        List<UUID> v = viewers(2);
        try (PacketFrame frame = coordinator.openFrame()) {
            coordinator.addOrderedRemoves(List.of(v.get(0)), () -> new int[]{1});
            coordinator.addOrdered(List.of(v.get(1)), PacketPriority.CRITICAL, () -> List.of(spawn(9)));
            coordinator.addOrderedRemoves(List.of(v.get(0)), () -> new int[]{2});
        }
        awaitSends(2);
        assertEquals(List.of("REMOVE 1 2"), trace(v.get(0)));
        assertEquals(List.of("SPAWN 9"), trace(v.get(1)));
    }

    @Test
    void identicalViewersShareOnePacketAndOneCoalesce() throws Exception {
        List<UUID> viewers = viewers(30);
        try (PacketFrame frame = coordinator.openFrame()) {
            for (UUID viewer : viewers) {
                coordinator.addOrderedRemoves(List.of(viewer), () -> new int[]{10});
                coordinator.addOrderedRemoves(List.of(viewer), () -> new int[]{11});
            }
        }
        awaitSends(30);
        assertEquals(1, bridge.coalesceCalls(), "one coalesce across identical viewers");
        Object first = bridge.packetsFor(viewers.get(0)).get(0);
        for (UUID viewer : viewers) {
            assertEquals(1, bridge.packetsFor(viewer).size());
            assertSame(first, bridge.packetsFor(viewer).get(0), "the remove packet is interned");
        }
        assertEquals(List.of("REMOVE 10 11"), trace(viewers.get(0)));
        assertEquals(30, coordinator.deliveredPackets(), "one real packet per viewer after the merge");
    }

    @Test
    void noOpenFrameReturnsFalse() {
        assertFalse(coordinator.addOrderedRemoves(List.of(UUID.randomUUID()), () -> new int[]{1}));
    }
}
