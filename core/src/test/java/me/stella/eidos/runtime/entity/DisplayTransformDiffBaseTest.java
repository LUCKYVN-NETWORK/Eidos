package me.stella.eidos.runtime.entity;

import me.stella.eidos.api.ScopeId;
import me.stella.eidos.execution.contract.ExecutionMode;
import me.stella.eidos.execution.engine.ResilientExecutionEngine;
import me.stella.eidos.platform.bridge.ClientProtocolGate;
import me.stella.eidos.platform.network.PacketFrameCoordinator;
import me.stella.eidos.platform.spatial.PlayerSpatialIndex;
import me.stella.eidos.runtime.model.DisplayAppearance;
import me.stella.eidos.runtime.model.EntityPosition;
import me.stella.eidos.runtime.model.Transform;
import me.stella.eidos.runtime.tracking.VirtualEntityManager;
import me.stella.eidos.testsupport.FakePlatformBridge;
import me.stella.eidos.testsupport.FakeSyncDispatcher;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.UUID;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.assertEquals;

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
}
