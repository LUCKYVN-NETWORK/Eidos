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

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.UUID;
import java.util.function.BooleanSupplier;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

/** Drain requests made on the main thread start when the tick ends; other threads and disabled mode start at once. */
class TickAlignedDrainTest {

    private static final int VIEW_LIMIT = 50;

    private FakeSyncDispatcher sync;
    private ResilientExecutionEngine engine;
    private FakePlatformBridge bridge;
    private PlayerSpatialIndex spatialIndex;
    private PacketFrameCoordinator frames;
    private VirtualEntityManager manager;
    private final UUID world = UUID.randomUUID();
    private final List<UUID> viewers = new ArrayList<>();

    @BeforeEach
    void setUp() {
        Logger log = Logger.getLogger("TickAlignedDrainTest");
        sync = new FakeSyncDispatcher();
        engine = new ResilientExecutionEngine(log, sync, 4);
        bridge = new FakePlatformBridge();
        spatialIndex = new PlayerSpatialIndex(bridge, engine, log);
        frames = new PacketFrameCoordinator(bridge, engine, spatialIndex, log);
        manager = new VirtualEntityManager(bridge, engine, spatialIndex, frames, new ClientProtocolGate(),
                VIEW_LIMIT, ExecutionMode.VIRTUAL);
        HashMap<UUID, PlayerSnapshot> snapshot = new HashMap<>();
        for (int i = 0; i < 6; i++) {
            UUID v = UUID.randomUUID();
            viewers.add(v);
            snapshot.put(v, new PlayerSnapshot(v, world, i * 0.5, 64, 0, bridge.createHandle(v)));
        }
        spatialIndex.setSnapshot(snapshot);
    }

    @AfterEach
    void tearDown() {
        manager.despawnAll();
        frames.clearAllPipelines();
        spatialIndex.shutdown();
        engine.close();
        sync.close();
    }

    private void onMain(Runnable work) {
        sync.runSync(work).join();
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
        long deadline = System.nanoTime() + 5_000_000_000L;
        while (System.nanoTime() < deadline) {
            if (condition.getAsBoolean()) {
                return;
            }
            sleep(2);
        }
        fail("timed out waiting for: " + what);
    }

    private VirtualArmorStandEntity stand(double x) {
        return manager.createArmorStand(ScopeId.RUNTIME, EntityPosition.of(world, x, 64, 0), ArmorStandState.DEFAULT);
    }

    private long count(UUID viewer, String kind) {
        return bridge.flattenedPacketsFor(viewer).stream().filter(p -> p.kind().equals(kind)).count();
    }

    private long removedIds(UUID viewer) {
        return bridge.flattenedPacketsFor(viewer).stream().filter(p -> p.kind().equals("REMOVE"))
                .mapToLong(p -> ((int[]) p.detail()).length).sum();
    }

    @Test
    void mainThreadChangesDoNotStartADrainBeforeTickEnd() {
        manager.enableTickAlignedDrains();
        VirtualArmorStandEntity entity = stand(2);

        onMain(() -> entity.addViewer(viewers.get(0)));
        sleep(200);

        assertFalse(entity.isRenderedFor(viewers.get(0)), "nothing drained before the tick ends");
        assertTrue(bridge.deliveries().isEmpty());

        manager.onTickEnd();
        await("entity rendered after tick end", () -> entity.isRenderedFor(viewers.get(0)));
    }

    @Test
    void viewersAddedWithinOneTickSpawnExactlyTheViewLimitWithoutRemoves() {
        manager.enableTickAlignedDrains();
        List<VirtualArmorStandEntity> stands = new ArrayList<>();
        for (int i = 0; i < 200; i++) {
            stands.add(stand(1 + i * 0.05));
        }

        onMain(() -> {
            for (VirtualArmorStandEntity s : stands) {
                for (UUID v : viewers) {
                    s.addViewer(v);
                }
            }
        });
        manager.onTickEnd();

        await("every viewer is at the view limit", () -> viewers.stream().allMatch(
                v -> stands.stream().filter(s -> s.isRenderedFor(v)).count() == VIEW_LIMIT));
        sleep(300);
        for (UUID v : viewers) {
            assertEquals(VIEW_LIMIT, count(v, "SPAWN_AS"));
            assertEquals(0, removedIds(v));
        }
    }

    @Test
    void destroyLoopWithinOneTickSendsOneRemovePacketPerViewer() {
        manager.enableTickAlignedDrains();
        List<VirtualArmorStandEntity> stands = new ArrayList<>();
        for (int i = 0; i < 30; i++) {
            stands.add(stand(1 + i * 0.1));
        }
        onMain(() -> stands.forEach(s -> viewers.forEach(s::addViewer)));
        manager.onTickEnd();
        await("rendered", () -> stands.stream().allMatch(s -> viewers.stream().allMatch(s::isRenderedFor)));
        sleep(300);
        bridge.clearDeliveries();

        onMain(() -> stands.forEach(VirtualArmorStandEntity::destroy));
        sleep(150);
        assertEquals(0, removedIds(viewers.get(0)), "no remove before the tick ends");
        manager.onTickEnd();

        await("removes delivered", () -> viewers.stream().allMatch(v -> removedIds(v) == stands.size()));
        sleep(300);
        for (UUID v : viewers) {
            assertEquals(1, count(v, "REMOVE"));
        }
    }

    @Test
    void requestFromAnotherThreadDrainsWithoutTickEnd() {
        manager.enableTickAlignedDrains();
        VirtualArmorStandEntity entity = stand(2);

        entity.addViewer(viewers.get(0));

        await("entity rendered without a tick end", () -> entity.isRenderedFor(viewers.get(0)));
    }

    @Test
    void disabledModeDrainsMainThreadRequestsAtOnce() {
        VirtualArmorStandEntity entity = stand(2);

        onMain(() -> entity.addViewer(viewers.get(0)));

        await("entity rendered without a tick end", () -> entity.isRenderedFor(viewers.get(0)));
    }

    @Test
    void disablingStartsADrainForARequestStillWaiting() {
        manager.enableTickAlignedDrains();
        VirtualArmorStandEntity entity = stand(2);
        onMain(() -> entity.addViewer(viewers.get(0)));
        sleep(100);
        assertFalse(entity.isRenderedFor(viewers.get(0)));

        manager.disableTickAlignedDrains();

        await("entity rendered after disabling", () -> entity.isRenderedFor(viewers.get(0)));
    }

    @Test
    void requestMadeWhileADrainRunsIsDrainedAtTheNextTickEnd() {
        manager.enableTickAlignedDrains();
        VirtualArmorStandEntity first = stand(2);
        VirtualArmorStandEntity second = stand(3);
        onMain(() -> first.addViewer(viewers.get(0)));
        manager.onTickEnd();
        // Whether or not the first drain is still running, the later request must not be lost.
        onMain(() -> second.addViewer(viewers.get(0)));
        sleep(20);
        manager.onTickEnd();

        await("both rendered", () -> first.isRenderedFor(viewers.get(0)) && second.isRenderedFor(viewers.get(0)));
    }
}
