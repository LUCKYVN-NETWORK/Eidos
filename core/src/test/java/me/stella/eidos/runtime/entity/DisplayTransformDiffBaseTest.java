package me.stella.eidos.runtime.entity;

import me.stella.eidos.api.ScopeId;
import me.stella.eidos.execution.contract.ExecutionMode;
import me.stella.eidos.execution.engine.ResilientExecutionEngine;
import me.stella.eidos.platform.bridge.ClientProtocolGate;
import me.stella.eidos.platform.network.PacketFrame;
import me.stella.eidos.platform.network.PacketFrameCoordinator;
import me.stella.eidos.platform.spatial.PlayerSnapshot;
import me.stella.eidos.platform.spatial.PlayerSpatialIndex;
import me.stella.eidos.runtime.model.DisplayAppearance;
import me.stella.eidos.runtime.model.EntityPosition;
import me.stella.eidos.runtime.model.Transform;
import me.stella.eidos.runtime.tracking.VirtualEntityManager;
import me.stella.eidos.testsupport.FakePlatformBridge;
import me.stella.eidos.testsupport.FakePlatformBridge.PacketRecord;
import me.stella.eidos.testsupport.FakeSyncDispatcher;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.BooleanSupplier;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The transform diff of the shared dirty-metadata packet must be taken against what viewers that are already
 * rendered last received, whatever spawns or resyncs happen in between. The builders are driven in sequence
 * on one thread so each interleaving is exact.
 */
class DisplayTransformDiffBaseTest {

    private FakeSyncDispatcher sync;
    private ResilientExecutionEngine engine;
    private FakePlatformBridge bridge;
    private PlayerSpatialIndex spatialIndex;
    private PacketFrameCoordinator frames;
    private VirtualEntityManager manager;
    private final UUID world = UUID.randomUUID();

    private static Transform at(float x) {
        return Transform.builder().translation(x, 0.0f, 0.0f).build();
    }

    @BeforeEach
    void setUp() {
        Logger log = Logger.getLogger("DisplayTransformDiffBaseTest");
        sync = new FakeSyncDispatcher();
        engine = new ResilientExecutionEngine(log, sync, 2);
        bridge = new FakePlatformBridge();
        spatialIndex = new PlayerSpatialIndex(bridge, engine, log);
        frames = new PacketFrameCoordinator(bridge, engine, spatialIndex, log);
        manager = new VirtualEntityManager(bridge, engine, spatialIndex, frames, new ClientProtocolGate(),
                100, ExecutionMode.VIRTUAL);
    }

    @AfterEach
    void tearDown() {
        manager.despawnAll();
        frames.clearAllPipelines();
        spatialIndex.shutdown();
        engine.close();
        sync.close();
    }

    private VirtualDisplayEntity display(Transform initial) {
        return new VirtualDisplayEntity(manager, ScopeId.RUNTIME, 777_001,
                VirtualDisplayEntity.Content.block(org.bukkit.Material.STONE, null),
                EntityPosition.of(world, 0, 64, 0), initial, DisplayAppearance.DEFAULT);
    }

    @Test
    void spawnBuiltBetweenChangeAndFlushDoesNotConsumeTheDiff() {
        Transform t0 = at(0f);
        Transform t1 = at(1f);
        VirtualDisplayEntity display = display(t0);

        display.setTransform(t1);
        display.buildSpawnPackets(display.position()); // a new viewer's spawn lands before the flush
        bridge.transformDiffBases().clear();
        display.buildDirtyMetadataPackets();

        assertEquals(1, bridge.transformDiffBases().size());
        assertEquals(t0, bridge.transformDiffBases().get(0),
                "viewers already rendered last saw t0, so the flush must diff against it");
    }

    @Test
    void resyncDoesNotAdvanceTheDiffBase() {
        Transform t0 = at(0f);
        Transform t1 = at(1f);
        VirtualDisplayEntity display = display(t0);

        display.setTransform(t1);
        display.buildResyncMetadataPackets(0); // one congested viewer is resynced before the shared flush
        bridge.transformDiffBases().clear();
        display.buildDirtyMetadataPackets();

        assertEquals(1, bridge.transformDiffBases().size());
        assertEquals(t0, bridge.transformDiffBases().get(0));
    }

    @Test
    void consecutiveFlushesChainFromTheLastFlushedTransform() {
        Transform t0 = at(0f);
        Transform t1 = at(1f);
        Transform t2 = at(2f);
        VirtualDisplayEntity display = display(t0);

        display.setTransform(t1);
        display.buildDirtyMetadataPackets();
        display.buildSpawnPackets(display.position());
        display.setTransform(t2);
        bridge.transformDiffBases().clear();
        display.buildDirtyMetadataPackets();

        assertEquals(t1, bridge.transformDiffBases().get(0));
    }

    @Test
    void lateJoiningViewerReceivesActiveInterpolationDurationOnSpawn() throws Exception {
        UUID viewerA = UUID.randomUUID();
        UUID viewerB = UUID.randomUUID();
        PlayerSnapshot snapA = new PlayerSnapshot(viewerA, world, 0, 64, 0, bridge.createHandle(viewerA));
        PlayerSnapshot snapB = new PlayerSnapshot(viewerB, world, 0, 64, 0, bridge.createHandle(viewerB));
        spatialIndex.setSnapshot(Map.of(viewerA, snapA));

        VirtualDisplayEntity display = manager.createDisplay(
                ScopeId.RUNTIME,
                EntityPosition.of(world, 2, 64, 0),
                VirtualDisplayEntity.Content.block(org.bukkit.Material.STONE, null),
                Transform.IDENTITY,
                DisplayAppearance.DEFAULT
        );
        display.addViewer(viewerA);
        awaitCondition(() -> display.isRenderedFor(viewerA), 2000);

        Transform t1 = Transform.builder().translation(1f, 0f, 0f).interpolationDuration(3).build();
        try (PacketFrame frame = frames.openFrame()) {
            display.setTransform(t1);
        }
        awaitCondition(() -> bridge.flattenedPacketsFor(viewerA).stream()
                .anyMatch(p -> p.kind().equals("TRANSFORM_DISPLAY") && t1.equals(p.detail())), 2000);

        spatialIndex.setSnapshot(Map.of(viewerA, snapA, viewerB, snapB));
        display.addViewer(viewerB);
        awaitCondition(() -> display.isRenderedFor(viewerB)
                && bridge.flattenedPacketsFor(viewerB).stream().anyMatch(p -> p.kind().equals("META_DISPLAY")), 2000);

        List<PacketRecord> viewerBSpawns = bridge.flattenedPacketsFor(viewerB).stream()
                .filter(p -> p.kind().equals("META_DISPLAY"))
                .toList();
        assertEquals(1, viewerBSpawns.size());
        Transform spawnedTransform = (Transform) viewerBSpawns.get(0).detail();
        assertEquals(t1, spawnedTransform);
        assertEquals(3, spawnedTransform.interpolationDuration());

        Transform t2 = Transform.builder().translation(2f, 0f, 0f).interpolationDuration(3).build();
        bridge.transformDiffBases().clear();
        try (PacketFrame frame = frames.openFrame()) {
            display.setTransform(t2);
        }
        awaitCondition(() -> bridge.flattenedPacketsFor(viewerB).stream()
                .anyMatch(p -> p.kind().equals("TRANSFORM_DISPLAY") && t2.equals(p.detail())), 2000);
        assertEquals(List.of(t1), bridge.transformDiffBases());
    }

    private static void awaitCondition(BooleanSupplier condition, long timeoutMs) throws InterruptedException {
        long deadline = System.currentTimeMillis() + timeoutMs;
        while (!condition.getAsBoolean() && System.currentTimeMillis() < deadline) {
            Thread.sleep(10);
        }
        assertTrue(condition.getAsBoolean(), "Condition did not become true within " + timeoutMs + "ms");
    }
}
