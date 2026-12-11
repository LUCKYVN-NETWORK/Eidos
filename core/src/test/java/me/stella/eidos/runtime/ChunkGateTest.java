package me.stella.eidos.runtime;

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

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import java.util.function.BooleanSupplier;
import java.util.logging.Level;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.fail;

/** The chunk gate: an entity is only shown to a viewer whose client holds the entity's chunk. */
class ChunkGateTest {

    private static final long AWAIT_MILLIS = 5_000L;

    private FakeSyncDispatcher sync;
    private ResilientExecutionEngine engine;
    private FakePlatformBridge bridge;
    private PlayerSpatialIndex spatialIndex;
    private PacketFrameCoordinator frameCoordinator;
    private VirtualEntityManager manager;
    private final UUID world = UUID.randomUUID();
    private final Map<UUID, PlayerSnapshot> snapshot = new HashMap<>();

    @BeforeEach
    void setUp() {
        Logger log = Logger.getLogger("ChunkGateTest");
        log.setLevel(Level.OFF);
        sync = new FakeSyncDispatcher();
        engine = new ResilientExecutionEngine(log, sync, 4);
        bridge = new FakePlatformBridge();
        spatialIndex = new PlayerSpatialIndex(bridge, engine, log);
        frameCoordinator = new PacketFrameCoordinator(bridge, engine, spatialIndex, log);
        manager = new VirtualEntityManager(bridge, engine, spatialIndex, frameCoordinator, new ClientProtocolGate(),
                50, ExecutionMode.VIRTUAL);
    }

    @AfterEach
    void tearDown() {
        manager.despawnAll();
        frameCoordinator.clearAllPipelines();
        spatialIndex.shutdown();
        engine.close();
        sync.close();
    }

    private UUID viewerAtOrigin() {
        UUID v = UUID.randomUUID();
        snapshot.put(v, new PlayerSnapshot(v, world, 0, 64, 0, bridge.createHandle(v)));
        spatialIndex.setSnapshot(new HashMap<>(snapshot));
        return v;
    }

    private VirtualArmorStandEntity stand(double x, double z) {
        return manager.createArmorStand(ScopeId.RUNTIME, EntityPosition.of(world, x, 64, z), ArmorStandState.DEFAULT);
    }

    private static void sleep(long ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            fail("interrupted");
        }
    }

    private static void await(String what, BooleanSupplier condition) {
        long deadline = System.nanoTime() + AWAIT_MILLIS * 1_000_000L;
        while (System.nanoTime() < deadline) {
            if (condition.getAsBoolean()) {
                return;
            }
            sleep(5);
        }
        fail("timed out waiting for: " + what);
    }

    private static void holds(String what, long millis, BooleanSupplier condition) {
        long deadline = System.nanoTime() + millis * 1_000_000L;
        while (System.nanoTime() < deadline) {
            if (!condition.getAsBoolean()) {
                fail("stopped holding: " + what);
            }
            sleep(5);
        }
    }

    private int count(UUID viewer, String kind) {
        int n = 0;
        for (FakePlatformBridge.PacketRecord record : bridge.flattenedPacketsFor(viewer)) {
            if (record.kind().equals(kind)) {
                n++;
            }
        }
        return n;
    }

    @Test
    void entityInAChunkNotSentIsNotSpawnedAndSpawnsWhenTheChunkArrives() {
        UUID viewer = viewerAtOrigin();
        spatialIndex.chunks().track(viewer, world);
        VirtualArmorStandEntity entity = stand(40, 8); // chunk (2, 0)
        entity.addViewer(viewer);

        holds("not spawned without its chunk", 300, () -> !entity.isRenderedFor(viewer) && !entity.isDesiredFor(viewer));
        assertEquals(0, count(viewer, "SPAWN_AS"));

        spatialIndex.chunks().markSent(viewer, world, 2, 0);
        manager.markBudgetDirty(viewer);
        await("spawned once the chunk is sent", () -> entity.isRenderedFor(viewer));
        await("spawn delivered", () -> count(viewer, "SPAWN_AS") >= 1);
        assertEquals(1, count(viewer, "SPAWN_AS"));
    }

    @Test
    void unloadingTheChunkRemovesTheEntityFromThatViewerOnly() {
        UUID viewer = viewerAtOrigin();
        UUID other = viewerAtOrigin();
        spatialIndex.chunks().markSent(viewer, world, 2, 0);
        spatialIndex.chunks().markSent(other, world, 2, 0);
        VirtualArmorStandEntity entity = stand(40, 8);
        entity.addViewer(viewer);
        entity.addViewer(other);
        await("rendered for both", () -> entity.isRenderedFor(viewer) && entity.isRenderedFor(other));

        spatialIndex.chunks().markUnsent(viewer, world, 2, 0);
        manager.markBudgetDirty(viewer);

        await("removed for the viewer that dropped the chunk", () -> !entity.isRenderedFor(viewer));
        await("remove delivered", () -> count(viewer, "REMOVE") == 1);
        holds("still shown to the viewer holding the chunk", 200, () -> entity.isRenderedFor(other));
        assertEquals(0, count(other, "REMOVE"));
    }

    @Test
    void aViewerWithoutChunkInformationSeesEverythingInRange() {
        UUID viewer = viewerAtOrigin();
        VirtualArmorStandEntity entity = stand(40, 8);
        entity.addViewer(viewer);
        await("rendered while the viewer is untracked", () -> entity.isRenderedFor(viewer));
    }

    @Test
    void chunksOfAnotherWorldDoNotCount() {
        UUID viewer = viewerAtOrigin();
        spatialIndex.chunks().markSent(viewer, UUID.randomUUID(), 2, 0);
        VirtualArmorStandEntity entity = stand(40, 8);
        entity.addViewer(viewer);
        holds("not rendered from another world's chunk set", 300, () -> !entity.isRenderedFor(viewer));
    }

    @Test
    void negativeCoordinatesMapToTheirOwnChunk() {
        UUID viewer = viewerAtOrigin();
        spatialIndex.chunks().markSent(viewer, world, -1, -1);
        VirtualArmorStandEntity inside = stand(-0.5, -16);
        VirtualArmorStandEntity outside = stand(0.5, -16);
        inside.addViewer(viewer);
        outside.addViewer(viewer);
        await("chunk (-1,-1) entity rendered", () -> inside.isRenderedFor(viewer));
        holds("chunk (0,-1) entity not rendered", 300, () -> !outside.isRenderedFor(viewer));
    }

    @Test
    void pinnedEntitiesIgnoreTheGate() {
        UUID viewer = viewerAtOrigin();
        spatialIndex.chunks().track(viewer, world);
        VirtualArmorStandEntity pinned = stand(40, 8);
        pinned.addViewer(viewer);
        pinned.pinViewer(viewer);
        await("pinned entity rendered without its chunk", () -> pinned.isRenderedFor(viewer));
    }
}
