package me.stella.eidos.runtime.entity;

import me.stella.eidos.api.ScopeId;
import me.stella.eidos.execution.contract.ExecutionMode;
import me.stella.eidos.execution.engine.ResilientExecutionEngine;
import me.stella.eidos.platform.bridge.ClientProtocolGate;
import me.stella.eidos.platform.network.PacketFrame;
import me.stella.eidos.platform.network.PacketFrameCoordinator;
import me.stella.eidos.platform.spatial.PlayerSnapshot;
import me.stella.eidos.platform.spatial.PlayerSpatialIndex;
import me.stella.eidos.runtime.model.ArmorStandState;
import me.stella.eidos.runtime.model.EntityPosition;
import me.stella.eidos.runtime.tracking.VirtualEntityManager;
import me.stella.eidos.testsupport.FakePlatformBridge;
import me.stella.eidos.testsupport.FakePlatformBridge.PacketRecord;
import me.stella.eidos.testsupport.FakeSyncDispatcher;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

/**
 * Updates recorded in frames on different threads can be delivered in another order than they were built. The
 * delivery guard keeps the viewer's client consistent: stale moves and metadata are dropped, a delta that lost
 * its predecessor becomes an absolute position, an update from before a respawn is dropped, and metadata that
 * was dropped is sent again in full.
 */
class DeliveryOrderGuardTest {

    private static final long AWAIT_MILLIS = 5_000L;
    private static final ArmorStandState FIRST_STATE = ArmorStandState.builder().small(true).build();
    private static final ArmorStandState SECOND_STATE = ArmorStandState.builder().marker(true).build();

    private FakeSyncDispatcher sync;
    private ResilientExecutionEngine engine;
    private FakePlatformBridge bridge;
    private PlayerSpatialIndex spatialIndex;
    private PacketFrameCoordinator frames;
    private VirtualEntityManager manager;
    private final UUID world = UUID.randomUUID();
    private final Map<UUID, PlayerSnapshot> snapshot = new HashMap<>();
    private UUID viewer;
    private VirtualArmorStandEntity entity;

    @BeforeEach
    void setUp() {
        Logger log = Logger.getLogger("DeliveryOrderGuardTest");
        sync = new FakeSyncDispatcher();
        engine = new ResilientExecutionEngine(log, sync, 4);
        bridge = new FakePlatformBridge();
        spatialIndex = new PlayerSpatialIndex(bridge, engine, log);
        frames = new PacketFrameCoordinator(bridge, engine, spatialIndex, log);
        manager = new VirtualEntityManager(bridge, engine, spatialIndex, frames, new ClientProtocolGate(),
                1_000, ExecutionMode.VIRTUAL);
        viewer = UUID.randomUUID();
        snapshot.put(viewer, new PlayerSnapshot(viewer, world, 0, 64, 0, bridge.createHandle(viewer)));
        spatialIndex.setSnapshot(new HashMap<>(snapshot));
        entity = manager.createArmorStand(ScopeId.RUNTIME, EntityPosition.of(world, 1, 64, 0), ArmorStandState.DEFAULT);
        entity.addViewer(viewer);
        await("spawned", () -> entity.isRenderedFor(viewer) && count("SPAWN_AS") == 1);
        // The first move after a spawn is absolute; deliver one so later moves are deltas.
        entity.setPosition(at(1.5));
        await("warm-up move delivered", () -> count("POS_SYNC") == 1);
        sleep(60);
        bridge.clearDeliveries();
    }

    @AfterEach
    void tearDown() {
        manager.despawnAll();
        frames.clearAllPipelines();
        spatialIndex.shutdown();
        engine.close();
        sync.close();
    }

    /** A frame opened on its own thread: the action records into it, and it closes only when released. */
    private final class HeldFrame {
        private final CountDownLatch recorded = new CountDownLatch(1);
        private final CountDownLatch release = new CountDownLatch(1);
        private final Thread thread;

        HeldFrame(Runnable action) {
            thread = new Thread(() -> {
                try (PacketFrame frame = frames.openFrame()) {
                    action.run();
                    recorded.countDown();
                    release.await();
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                }
            });
            thread.start();
            try {
                assertTrue(recorded.await(AWAIT_MILLIS, TimeUnit.MILLISECONDS), "frame recorded");
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                fail("interrupted");
            }
        }

        void close() {
            release.countDown();
            try {
                thread.join(AWAIT_MILLIS);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                fail("interrupted");
            }
        }
    }

    private EntityPosition at(double x) {
        return EntityPosition.of(world, x, 64, 0);
    }

    private List<PacketRecord> delivered() {
        return bridge.flattenedPacketsFor(viewer);
    }

    private long count(String kind) {
        return delivered().stream().filter(r -> r.kind().equals(kind)).count();
    }

    private static void sleep(long millis) {
        try {
            Thread.sleep(millis);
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
            sleep(2);
        }
        fail("timed out waiting for: " + what);
    }

    @Test
    void staleDeltaIsDroppedAndTheLaterOneBecomesAnAbsoluteSync() {
        // Built in order A (x=2.0) then B (x=2.5); the frame holding B closes and delivers first.
        HeldFrame first = new HeldFrame(() -> entity.setPosition(at(2.0)));
        HeldFrame second = new HeldFrame(() -> entity.setPosition(at(2.5)));
        second.close();
        await("second frame delivered", () -> !delivered().isEmpty());
        first.close();
        sleep(150);

        List<PacketRecord> sent = delivered();
        assertEquals(0, count("REL_MOVE"), "no delta may reach a client that lacks its predecessor: " + sent);
        assertEquals(1, count("POS_SYNC"), "the stale delta is dropped: " + sent);
        assertEquals("2.5,64.0,0.0", sent.get(0).detail());
    }

    @Test
    void movesDeliveredInBuildOrderStayRelative() {
        entity.setPosition(at(2.0));
        await("first move", () -> count("REL_MOVE") == 1);
        entity.setPosition(at(2.5));
        await("second move", () -> count("REL_MOVE") == 2);
        assertEquals(0, count("POS_SYNC"));
    }

    @Test
    void updateFromBeforeARespawnIsDroppedAfterIt() {
        HeldFrame stale = new HeldFrame(() -> entity.setPosition(at(2.0)));
        long before = entity.deliveryGeneration(viewer);

        entity.removeViewer(viewer);
        await("despawned", () -> count("REMOVE") == 1 && !entity.isRenderedFor(viewer));
        entity.addViewer(viewer);
        await("respawned", () -> count("SPAWN_AS") == 1);
        sleep(60);
        assertEquals(before + 1, entity.deliveryGeneration(viewer), "a respawn raises the generation");
        bridge.clearDeliveries();

        stale.close();
        sleep(150);
        assertEquals(0, count("REL_MOVE") + count("POS_SYNC"), "stale move after respawn: " + delivered());
    }

    @Test
    void metadataDeliveredAfterNewerMetadataIsDroppedAndSentAgainInFull() {
        HeldFrame older = new HeldFrame(() -> entity.setState(FIRST_STATE));
        HeldFrame newer = new HeldFrame(() -> entity.setState(SECOND_STATE));
        newer.close();
        await("newer delivered", () -> count("META_AS") == 1);
        older.close();
        await("full metadata sent again", () -> count("META_AS") == 2);
        sleep(100);

        List<PacketRecord> metas = delivered().stream().filter(r -> r.kind().equals("META_AS")).toList();
        assertEquals(2, metas.size(), "stale metadata dropped, current state resent: " + metas);
        assertEquals(SECOND_STATE, metas.get(0).detail());
        assertEquals(SECOND_STATE, metas.get(1).detail());
    }

    @Test
    void despawnWorldChangeAndAbandonedSpawnKeepTheRecord() {
        long generation = entity.deliveryGeneration(viewer);
        assertEquals(1, entity.deliveryStateCount());
        entity.removeViewer(viewer);
        await("despawned", () -> !entity.isRenderedFor(viewer));
        assertEquals(1, entity.deliveryStateCount());
        assertEquals(generation, entity.deliveryGeneration(viewer));
        entity.clearRenderedOnWorldChange(viewer);
        assertEquals(1, entity.deliveryStateCount());
        assertEquals(generation, entity.deliveryGeneration(viewer));
    }

    @Test
    void quitRemovesTheViewerRecord() {
        assertEquals(1, entity.deliveryStateCount());
        entity.clearViewerStateOnDisconnect(viewer);
        assertEquals(0, entity.deliveryStateCount());
        assertEquals(0L, entity.deliveryGeneration(viewer));
    }

    @Test
    void destroyRemovesEveryViewerRecord() {
        UUID other = UUID.randomUUID();
        snapshot.put(other, new PlayerSnapshot(other, world, 0, 64, 0, bridge.createHandle(other)));
        spatialIndex.setSnapshot(new HashMap<>(snapshot));
        entity.addViewer(other);
        // The rendered mark is set before the spawn build creates the delivery record.
        await("second viewer recorded", () -> entity.isRenderedFor(other) && entity.deliveryStateCount() == 2);
        entity.destroy();
        assertFalse(entity.isRenderedFor(viewer));
        assertEquals(0, entity.deliveryStateCount());
    }
}
