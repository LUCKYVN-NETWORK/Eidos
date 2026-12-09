package me.stella.eidos.platform;

import me.stella.eidos.execution.engine.ResilientExecutionEngine;
import me.stella.eidos.platform.network.PacketFrame;
import me.stella.eidos.platform.network.PacketFrameCoordinator;
import me.stella.eidos.platform.network.TrafficShaperConfig;
import me.stella.eidos.platform.spatial.PlayerSnapshot;
import me.stella.eidos.platform.spatial.PlayerSpatialIndex;
import me.stella.eidos.testsupport.FakePlatformBridge;
import me.stella.eidos.testsupport.FakeSyncDispatcher;
import org.bukkit.configuration.file.YamlConfiguration;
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

    /** Reserved viewers' pipelines wait for their frame to build, which only a virtual thread can do cheaply. */
    @Test
    void viewerPipelinesRunOnVirtualThreads() throws Exception {
        CompletableFuture<Boolean> virtual = new CompletableFuture<>();
        UUID viewer = UUID.randomUUID();
        spatialIndex.setSnapshot(Map.of(viewer, new PlayerSnapshot(viewer, UUID.randomUUID(), 0, 64, 0,
                bridge.createHandle(viewer))));
        coordinator.pipelineFor(viewer).schedule(() -> virtual.complete(Thread.currentThread().isVirtual()));
        assertTrue(virtual.get(2, TimeUnit.SECONDS), "viewer pipeline ran on a platform thread");
    }

    @Test
    void viewerUnknownToTheSpatialIndexGetsNoPipeline() throws Exception {
        UUID departed = UUID.randomUUID();
        CompletableFuture<Boolean> ran = new CompletableFuture<>();
        coordinator.pipelineFor(departed).schedule(() -> ran.complete(true));
        assertThrows(java.util.concurrent.TimeoutException.class, () -> ran.get(200, TimeUnit.MILLISECONDS));
        assertEquals(0, coordinator.pipelineFor(departed).pendingCount());
        coordinator.forgetViewer(departed);
        coordinator.pipelineFor(departed);
        java.lang.reflect.Field field = PacketFrameCoordinator.class.getDeclaredField("pipelines");
        field.setAccessible(true);
        assertFalse(((Map<?, ?>) field.get(coordinator)).containsKey(departed));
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

    @Test
    void deliveredPacketsCountsSubPacketsInPreBundledInputsAndYamlConfigSupportsFallbackKey() throws Exception {
        UUID world = UUID.randomUUID();
        UUID viewer = UUID.randomUUID();
        spatialIndex.setSnapshot(Map.of(viewer, new PlayerSnapshot(viewer, world, 0, 64, 0, bridge.createHandle(viewer))));

        FakePlatformBridge.CoalescedBundle preBundled = new FakePlatformBridge.CoalescedBundle(List.of(
                new FakePlatformBridge.PacketRecord("P1", 1, "a"),
                new FakePlatformBridge.PacketRecord("P2", 2, "b"),
                new FakePlatformBridge.PacketRecord("P3", 3, "c")
        ));
        try (PacketFrame ignored = coordinator.openFrame()) {
            assertTrue(coordinator.addOrdered(List.of(viewer), () -> List.of(preBundled)));
        }

        long deadline = System.currentTimeMillis() + 2000;
        while (coordinator.deliveredSends() < 1 && System.currentTimeMillis() < deadline) {
            Thread.sleep(10);
        }
        assertEquals(1L, coordinator.deliveredSends());
        assertEquals(3L, coordinator.deliveredPackets());

        YamlConfiguration canonical = new YamlConfiguration();
        canonical.set("network.max-cosmetic-packets-per-viewer-per-tick", 77);
        assertEquals(77, TrafficShaperConfig.fromYaml(canonical).maxCosmeticPacketsPerViewerPerTick());

        YamlConfiguration legacy = new YamlConfiguration();
        legacy.set("network.max-cosmetic-packets-per-viewer-tick", 33);
        assertEquals(33, TrafficShaperConfig.fromYaml(legacy).maxCosmeticPacketsPerViewerPerTick());
    }
}
