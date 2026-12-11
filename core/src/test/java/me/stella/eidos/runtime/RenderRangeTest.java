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
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

/** Horizontal render range: shown within R and removed beyond R, with pinned and per-entity exemptions. */
class RenderRangeTest {

    private static final double RANGE = 100.0;
    private static final long AWAIT_MILLIS = 5_000L;
    private static final long SETTLE_MILLIS = 120L;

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
        Logger log = Logger.getLogger("RenderRangeTest");
        log.setLevel(Level.OFF);
        sync = new FakeSyncDispatcher();
        engine = new ResilientExecutionEngine(log, sync, 4);
        bridge = new FakePlatformBridge();
        spatialIndex = new PlayerSpatialIndex(bridge, engine, log);
        frameCoordinator = new PacketFrameCoordinator(bridge, engine, spatialIndex, log);
        manager = new VirtualEntityManager(bridge, engine, spatialIndex, frameCoordinator, new ClientProtocolGate(),
                50, RANGE, ExecutionMode.VIRTUAL);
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

    private VirtualArmorStandEntity stand(double x, double y, double z) {
        return manager.createArmorStand(ScopeId.RUNTIME, EntityPosition.of(world, x, y, z), ArmorStandState.DEFAULT);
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
    void entityBeyondRangeIsNotRenderedAndOneInsideIs() {
        UUID viewer = viewerAtOrigin();
        VirtualArmorStandEntity near = stand(60, 64, 0);
        VirtualArmorStandEntity far = stand(150, 64, 0);
        near.addViewer(viewer);
        far.addViewer(viewer);

        await("near rendered", () -> near.isRenderedFor(viewer));
        holds("far stays unrendered", 300, () -> !far.isRenderedFor(viewer) && !far.isDesiredFor(viewer));
        assertEquals(0, count(viewer, "REMOVE"), "an entity never sent needs no remove");
    }

    @Test
    void entityEntersAtRangeAndLeavesAsSoonAsItIsBeyondIt() {
        UUID viewer = viewerAtOrigin();
        VirtualArmorStandEntity entity = stand(100.5, 64, 0);
        entity.addViewer(viewer);
        holds("not rendered just beyond R", 300, () -> !entity.isRenderedFor(viewer));

        entity.setPosition(EntityPosition.of(world, 100, 64, 0));
        await("rendered at exactly R", () -> entity.isRenderedFor(viewer));

        entity.setPosition(EntityPosition.of(world, 100.5, 64, 0));
        await("removed just beyond R, with no exit margin", () -> !entity.isRenderedFor(viewer));
        await("remove delivered", () -> count(viewer, "REMOVE") == 1);

        entity.setPosition(EntityPosition.of(world, 100, 64, 0));
        await("respawned at R", () -> entity.isRenderedFor(viewer));
        assertEquals(2, count(viewer, "SPAWN_AS"));
    }

    @Test
    void crossingTheRangeEdgeSpawnsAndRemovesEachTime() {
        UUID viewer = viewerAtOrigin();
        VirtualArmorStandEntity entity = stand(95, 64, 0);
        entity.addViewer(viewer);
        await("rendered", () -> entity.isRenderedFor(viewer));

        for (int i = 0; i < 4; i++) {
            entity.setPosition(EntityPosition.of(world, 105, 64, 0));
            await("removed beyond R", () -> !entity.isRenderedFor(viewer));
            entity.setPosition(EntityPosition.of(world, 95, 64, 0));
            await("shown within R", () -> entity.isRenderedFor(viewer));
        }
        await("every crossing delivered", () -> count(viewer, "REMOVE") == 4);
        assertTrue(count(viewer, "SPAWN_AS") >= 5);
    }

    @Test
    void rangeUsesHorizontalDistance() {
        UUID viewer = viewerAtOrigin();
        VirtualArmorStandEntity high = stand(10, 64 + 400, 10);
        high.addViewer(viewer);
        await("a far-above entity within the horizontal range renders", () -> high.isRenderedFor(viewer));
    }

    @Test
    void pinnedEntityIgnoresTheRange() {
        UUID viewer = viewerAtOrigin();
        VirtualArmorStandEntity pinned = stand(900, 64, 0);
        VirtualArmorStandEntity plain = stand(901, 64, 0);
        pinned.addViewer(viewer);
        plain.addViewer(viewer);
        pinned.pinViewer(viewer);

        await("pinned rendered far beyond the range", () -> pinned.isRenderedFor(viewer));
        holds("unpinned neighbour is not", 300, () -> !plain.isRenderedFor(viewer));
    }

    @Test
    void perEntityRangeOverridesTheGlobalValue() {
        UUID viewer = viewerAtOrigin();
        VirtualArmorStandEntity wide = stand(300, 64, 0);
        VirtualArmorStandEntity forever = stand(5000, 64, 0);
        VirtualArmorStandEntity tight = stand(80, 64, 0);
        for (VirtualArmorStandEntity e : new VirtualArmorStandEntity[]{wide, forever, tight}) {
            e.addViewer(viewer);
        }
        await("tight entity rendered under the global range", () -> tight.isRenderedFor(viewer));
        assertFalse(wide.isRenderedFor(viewer));

        wide.setRenderRange(400);
        forever.setRenderRange(Double.POSITIVE_INFINITY);
        tight.setRenderRange(50);
        assertEquals(400.0, wide.renderRange());
        await("wider override renders", () -> wide.isRenderedFor(viewer));
        await("infinite override renders", () -> forever.isRenderedFor(viewer));
        await("tighter override stops rendering", () -> !tight.isRenderedFor(viewer));

        wide.setRenderRange(0);
        forever.setRenderRange(Double.NaN);
        tight.setRenderRange(-1);
        assertEquals(0.0, wide.renderRange());
        await("global range applies again", () -> !wide.isRenderedFor(viewer)
                && !forever.isRenderedFor(viewer) && tight.isRenderedFor(viewer));
    }

    @Test
    void zeroMeansUnlimited() {
        manager.setRenderRange(0);
        UUID viewer = viewerAtOrigin();
        VirtualArmorStandEntity far = stand(5000, 64, 5000);
        far.addViewer(viewer);
        await("rendered with no limit", () -> far.isRenderedFor(viewer));
    }

    @Test
    void changingTheGlobalRangeReranksViewers() {
        UUID viewer = viewerAtOrigin();
        VirtualArmorStandEntity entity = stand(150, 64, 0);
        entity.addViewer(viewer);
        holds("outside the range", 200, () -> !entity.isRenderedFor(viewer));

        manager.setRenderRange(200);
        assertEquals(200.0, manager.renderRange());
        await("inside the wider range", () -> entity.isRenderedFor(viewer));

        manager.setRenderRange(100);
        await("outside again", () -> !entity.isRenderedFor(viewer));
    }

    @Test
    void entitiesBeyondTheRangeDoNotTakeViewLimitSlots() {
        manager.setClientViewLimit(2);
        UUID viewer = viewerAtOrigin();
        VirtualArmorStandEntity a = stand(30, 64, 0);
        VirtualArmorStandEntity b = stand(60, 64, 0);
        VirtualArmorStandEntity c = stand(90, 64, 0);
        VirtualArmorStandEntity out = stand(500, 64, 0);
        for (VirtualArmorStandEntity e : new VirtualArmorStandEntity[]{a, b, c, out}) {
            e.addViewer(viewer);
        }
        await("two nearest rendered", () -> a.isRenderedFor(viewer) && b.isRenderedFor(viewer));
        holds("the third is over the limit, the far one out of range",
                300, () -> !c.isRenderedFor(viewer) && !out.isRenderedFor(viewer));
    }
}
