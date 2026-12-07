package me.stella.eidos.platform;

import me.stella.eidos.execution.engine.ResilientExecutionEngine;
import me.stella.eidos.platform.network.PacketFrame;
import me.stella.eidos.platform.network.PacketFrameCoordinator;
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
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.*;

class PacketFrameCoordinatorTest {

    private FakeSyncDispatcher sync;
    private ResilientExecutionEngine engine;
    private FakePlatformBridge bridge;
    private PlayerSpatialIndex spatialIndex;
    private PacketFrameCoordinator coordinator;

    @BeforeEach
    void setUp() {
        sync = new FakeSyncDispatcher();
        engine = new ResilientExecutionEngine(Logger.getLogger("FrameTest"), sync, 4);
        bridge = new FakePlatformBridge();
        spatialIndex = new PlayerSpatialIndex(bridge, engine, Logger.getLogger("FrameTest"));
        coordinator = new PacketFrameCoordinator(bridge, engine, spatialIndex, Logger.getLogger("FrameTest"));
    }

    @AfterEach
    void tearDown() {
        coordinator.clearAllPipelines();
        spatialIndex.shutdown();
        engine.close();
        sync.close();
    }

    @Test
    void coalescesNestedFramesAndDeduplicatesCoalesceAcrossManyViewers() throws Exception {
        UUID world = UUID.randomUUID();
        List<UUID> viewers = new ArrayList<>();
        Map<UUID, PlayerSnapshot> map = new HashMap<>();
        for (int i = 0; i < 100; i++) {
            UUID id = UUID.randomUUID();
            viewers.add(id);
            map.put(id, new PlayerSnapshot(id, world, 0, 64, 0, bridge.createHandle(id)));
        }
        spatialIndex.setSnapshot(map);

        CompletableFuture<Integer> areaReached;
        try (PacketFrame outer = coordinator.openFrame()) {
            assertTrue(coordinator.addOrdered(viewers, () -> List.of(
                    new FakePlatformBridge.PacketRecord("P1", 1, "a"),
                    new FakePlatformBridge.PacketRecord("P2", 1, "b")
            )));
            try (PacketFrame inner = coordinator.openFrame()) {
                assertSame(PacketFrame.NOOP, inner);
                areaReached = coordinator.addArea(world, 0, 64, 0, 32, () -> List.of(
                        new FakePlatformBridge.PacketRecord("PARTICLE", -1, "c")
                ));
            }
        }

        assertNotNull(areaReached);
        assertEquals(100, areaReached.get(2, TimeUnit.SECONDS));

        // Wait briefly for per-viewer SerialPipeline deliveries to complete
        long deadline = System.currentTimeMillis() + 2000;
        while (coordinator.deliveredSends() < 100 && System.currentTimeMillis() < deadline) {
            Thread.sleep(10);
        }
        assertEquals(100, coordinator.deliveredSends());
        assertEquals(300, coordinator.deliveredPackets());
        // 100 identical viewer packet lists -> coalesced only once!
        assertEquals(1, bridge.coalesceCalls());
    }
}
