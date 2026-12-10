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

import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.BooleanSupplier;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

/**
 * Observable render-budget behavior. Budget recalculation may run asynchronously, so every assertion about
 * rendering waits with a bounded poll instead of asserting right after the triggering call.
 */
class RenderBudgetBehaviorTest {

    private static final long AWAIT_MILLIS = 5_000L;
    private static final long HOLD_MILLIS = 400L;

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
        Logger log = Logger.getLogger("RenderBudgetBehaviorTest");
        sync = new FakeSyncDispatcher();
        engine = new ResilientExecutionEngine(log, sync, 4);
        bridge = new FakePlatformBridge();
        spatialIndex = new PlayerSpatialIndex(bridge, engine, log);
        frameCoordinator = new PacketFrameCoordinator(bridge, engine, spatialIndex, log);
        manager = new VirtualEntityManager(bridge, engine, spatialIndex, frameCoordinator, new ClientProtocolGate(),
                100, ExecutionMode.VIRTUAL);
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

    private VirtualArmorStandEntity stand(double x) {
        return manager.createArmorStand(ScopeId.RUNTIME, EntityPosition.of(world, x, 64, 0), ArmorStandState.DEFAULT);
    }

    private static void sleepQuietly(String what) {
        try {
            Thread.sleep(5);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            fail("interrupted while waiting for: " + what);
        }
    }

    private static void await(String what, BooleanSupplier condition) {
        long deadline = System.nanoTime() + AWAIT_MILLIS * 1_000_000L;
        while (System.nanoTime() < deadline) {
            if (condition.getAsBoolean()) {
                return;
            }
            sleepQuietly(what);
        }
        fail("timed out after " + AWAIT_MILLIS + " ms waiting for: " + what);
    }

    /** Asserts the condition keeps holding for {@link #HOLD_MILLIS}, polling every few milliseconds. */
    private static void holds(String what, BooleanSupplier condition) {
        long deadline = System.nanoTime() + HOLD_MILLIS * 1_000_000L;
        while (System.nanoTime() < deadline) {
            if (!condition.getAsBoolean()) {
                fail("condition stopped holding: " + what);
            }
            sleepQuietly(what);
        }
    }

    private Set<Integer> renderedIds(UUID viewer, List<VirtualArmorStandEntity> entities) {
        Set<Integer> out = new HashSet<>();
        for (VirtualArmorStandEntity e : entities) {
            if (e.isRenderedFor(viewer)) {
                out.add(e.entityId());
            }
        }
        return out;
    }

    private Set<Integer> ids(List<VirtualArmorStandEntity> entities, int from, int toExclusive) {
        Set<Integer> out = new HashSet<>();
        for (int i = from; i < toExclusive; i++) {
            out.add(entities.get(i).entityId());
        }
        return out;
    }

    private static Set<Integer> toSet(int[] ids) {
        Set<Integer> out = new HashSet<>();
        for (int id : ids) {
            out.add(id);
        }
        return out;
    }

    /** Entity id arrays of delivered REMOVE packets for the viewer, one entry per packet. */
    private List<int[]> removePackets(UUID viewer) {
        List<int[]> out = new ArrayList<>();
        for (FakePlatformBridge.PacketRecord record : bridge.flattenedPacketsFor(viewer)) {
            if (record.kind().equals("REMOVE")) {
                out.add((int[]) record.detail());
            }
        }
        return out;
    }

    private boolean removeDeliveredFor(UUID viewer, int entityId) {
        for (int[] ids : removePackets(viewer)) {
            for (int id : ids) {
                if (id == entityId) {
                    return true;
                }
            }
        }
        return false;
    }

    @SuppressWarnings("unchecked")
    private boolean hasPipeline(UUID viewer) {
        try {
            // PacketFrameCoordinator exposes no pipeline count or presence accessor; read its private map.
            Field field = PacketFrameCoordinator.class.getDeclaredField("pipelines");
            field.setAccessible(true);
            return ((Map<UUID, ?>) field.get(frameCoordinator)).containsKey(viewer);
        } catch (ReflectiveOperationException e) {
            throw new AssertionError(e);
        }
    }

    private boolean hasNoStateFor(UUID viewer, List<VirtualArmorStandEntity> entities) {
        for (VirtualArmorStandEntity e : entities) {
            if (e.isRenderedFor(viewer) || e.isDesiredFor(viewer) || e.logicalViewers().contains(viewer)) {
                return false;
            }
        }
        return !hasPipeline(viewer);
    }

    @Test
    void addViewerRendersNearestUpToLimitAndAlwaysRendersPinned() {
        manager.setClientViewLimit(5);
        UUID viewer = viewerAtOrigin();
        List<VirtualArmorStandEntity> entities = new ArrayList<>();
        for (int i = 1; i <= 12; i++) {
            entities.add(stand(i));
        }
        VirtualArmorStandEntity pinned = stand(500);
        entities.add(pinned);
        for (VirtualArmorStandEntity e : entities) {
            e.addViewer(viewer);
        }
        pinned.pinViewer(viewer);

        Set<Integer> expected = ids(entities, 0, 5);
        expected.add(pinned.entityId());
        await("5 nearest entities and the pinned one rendered", () -> renderedIds(viewer, entities).equals(expected));
        holds("rendered set stays the 5 nearest plus pinned", () -> renderedIds(viewer, entities).equals(expected));
        for (VirtualArmorStandEntity e : entities) {
            assertEquals(expected.contains(e.entityId()), e.isDesiredFor(viewer), "desired mirrors rendered");
        }
    }

    @Test
    void removeViewerStopsRenderingAndDeliversRemove() {
        UUID viewer = viewerAtOrigin();
        VirtualArmorStandEntity entity = stand(3);
        VirtualArmorStandEntity other = stand(4);
        entity.addViewer(viewer);
        other.addViewer(viewer);
        await("both rendered", () -> entity.isRenderedFor(viewer) && other.isRenderedFor(viewer));

        entity.removeViewer(viewer);

        await("entity no longer rendered nor desired",
                () -> !entity.isRenderedFor(viewer) && !entity.isDesiredFor(viewer));
        await("remove packet delivered", () -> removeDeliveredFor(viewer, entity.entityId()));
        assertFalse(entity.logicalViewers().contains(viewer));
        holds("other entity stays rendered, removed one is not respawned",
                () -> other.isRenderedFor(viewer) && !entity.isRenderedFor(viewer) && !entity.isDesiredFor(viewer));
        assertFalse(removeDeliveredFor(viewer, other.entityId()));
    }

    @Test
    void playerQuitLeavesNoViewerStateAndNoPipeline() {
        UUID viewer = viewerAtOrigin();
        UUID bystander = viewerAtOrigin();
        List<VirtualArmorStandEntity> entities = new ArrayList<>();
        for (int i = 1; i <= 8; i++) {
            VirtualArmorStandEntity e = stand(i);
            e.addViewer(viewer);
            e.addViewer(bystander);
            entities.add(e);
        }
        await("all rendered for both", () -> renderedIds(viewer, entities).size() == 8
                && renderedIds(bystander, entities).size() == 8);

        manager.handlePlayerQuit(viewer);
        frameCoordinator.forgetViewer(viewer); // what BukkitLifecycleBridge does right after the manager

        holds("no rendered/desired/logical state and no pipeline for the quit viewer",
                () -> hasNoStateFor(viewer, entities));
        assertEquals(8, renderedIds(bystander, entities).size(), "other viewers keep their entities");
        assertTrue(hasPipeline(bystander));
    }

    @Test
    void playerQuitRightAfterAddViewerLeavesNoState() {
        UUID viewer = viewerAtOrigin();
        List<VirtualArmorStandEntity> entities = new ArrayList<>();
        for (int i = 1; i <= 30; i++) {
            entities.add(stand(i));
        }
        for (VirtualArmorStandEntity e : entities) {
            e.addViewer(viewer);
        }
        manager.handlePlayerQuit(viewer); // no wait: asynchronous budget work may still be in flight
        frameCoordinator.forgetViewer(viewer);

        holds("quit viewer ends with no state and no pipeline", () -> hasNoStateFor(viewer, entities));
    }

    @Test
    void incumbentKeepsSlotAgainstSlightlyCloserChallengerUntilClearlyCloser() {
        manager.setClientViewLimit(1);
        UUID viewer = viewerAtOrigin();
        VirtualArmorStandEntity incumbent = stand(10);
        VirtualArmorStandEntity challenger = stand(20);
        incumbent.addViewer(viewer);
        await("incumbent rendered alone", () -> incumbent.isRenderedFor(viewer));
        challenger.addViewer(viewer);
        holds("challenger farther away is not rendered",
                () -> incumbent.isRenderedFor(viewer) && !challenger.isRenderedFor(viewer));

        challenger.setPosition(EntityPosition.of(world, 9.5, 64, 0)); // 0.95 d
        holds("incumbent keeps the slot at 0.95 d",
                () -> incumbent.isRenderedFor(viewer) && !challenger.isRenderedFor(viewer));

        challenger.setPosition(EntityPosition.of(world, 8.5, 64, 0)); // 0.85 d
        await("challenger takes the slot at 0.85 d",
                () -> challenger.isRenderedFor(viewer) && !incumbent.isRenderedFor(viewer));
        holds("slot assignment is stable",
                () -> challenger.isRenderedFor(viewer) && !incumbent.isRenderedFor(viewer));
    }

    @Test
    void despawnAllSendsOneBatchedRemovePerViewerAndRetiresEntities() {
        UUID v1 = viewerAtOrigin();
        UUID v2 = viewerAtOrigin();
        List<VirtualArmorStandEntity> entities = new ArrayList<>();
        for (int i = 1; i <= 6; i++) {
            VirtualArmorStandEntity e = stand(i);
            e.addViewer(v1);
            e.addViewer(v2);
            entities.add(e);
        }
        await("all rendered for both viewers", () -> renderedIds(v1, entities).size() == 6
                && renderedIds(v2, entities).size() == 6);
        bridge.clearDeliveries();

        manager.despawnAll();

        await("a remove per viewer", () -> !removePackets(v1).isEmpty() && !removePackets(v2).isEmpty());
        holds("exactly one remove per viewer", () -> removePackets(v1).size() == 1 && removePackets(v2).size() == 1);
        for (UUID v : List.of(v1, v2)) {
            assertEquals(ids(entities, 0, 6), toSet(removePackets(v).get(0)), "batched remove names all entities");
        }
        for (VirtualArmorStandEntity e : entities) {
            assertTrue(e.isDestroyed(), "despawnAll retires every entity");
            assertFalse(e.isRenderedFor(v1));
            assertFalse(e.isRenderedFor(v2));
        }

        bridge.clearDeliveries();
        UUID late = viewerAtOrigin();
        for (VirtualArmorStandEntity e : entities) {
            e.setPosition(EntityPosition.of(world, 2, 64, 2));
            e.addViewer(late);
            e.addViewer(v1);
        }
        holds("destroyed entities send nothing", () -> bridge.deliveries().isEmpty());
        for (VirtualArmorStandEntity e : entities) {
            assertFalse(e.isRenderedFor(late));
            assertFalse(e.isRenderedFor(v1));
        }
    }

    @Test
    void visibilityToggleTogglesRendering() {
        UUID viewer = viewerAtOrigin();
        VirtualArmorStandEntity entity = stand(3);
        VirtualArmorStandEntity other = stand(4);
        entity.addViewer(viewer);
        other.addViewer(viewer);
        await("rendered", () -> entity.isRenderedFor(viewer) && other.isRenderedFor(viewer));

        entity.setVisible(false);
        await("hidden entity not rendered", () -> !entity.isRenderedFor(viewer));
        await("remove delivered for hidden entity", () -> removeDeliveredFor(viewer, entity.entityId()));
        assertTrue(other.isRenderedFor(viewer));

        entity.setVisible(true);
        await("visible again renders", () -> entity.isRenderedFor(viewer));
        holds("stays rendered", () -> entity.isRenderedFor(viewer) && other.isRenderedFor(viewer));
    }

    @Test
    void viewerBlacklistTogglesRenderingForThatViewerOnly() {
        UUID blocked = viewerAtOrigin();
        UUID other = viewerAtOrigin();
        VirtualArmorStandEntity entity = stand(3);
        entity.addViewer(blocked);
        entity.addViewer(other);
        await("rendered for both", () -> entity.isRenderedFor(blocked) && entity.isRenderedFor(other));

        entity.setViewerBlacklisted(blocked, true);
        await("blacklisted viewer loses the entity", () -> !entity.isRenderedFor(blocked));
        await("remove delivered to blacklisted viewer", () -> removeDeliveredFor(blocked, entity.entityId()));
        assertTrue(entity.isRenderedFor(other));
        assertFalse(removeDeliveredFor(other, entity.entityId()));

        entity.setViewerBlacklisted(blocked, false);
        await("un-blacklisted viewer renders again", () -> entity.isRenderedFor(blocked));
        holds("both rendered", () -> entity.isRenderedFor(blocked) && entity.isRenderedFor(other));
    }
}
