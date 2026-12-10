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
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.*;

class VirtualEntityOwnerTest {

    private FakeSyncDispatcher sync;
    private ResilientExecutionEngine engine;
    private FakePlatformBridge bridge;
    private PlayerSpatialIndex spatialIndex;
    private PacketFrameCoordinator frameCoordinator;
    private VirtualEntityManager manager;
    private final UUID world = UUID.randomUUID();

    @BeforeEach
    void setUp() {
        sync = new FakeSyncDispatcher();
        engine = new ResilientExecutionEngine(Logger.getLogger("OwnerTest"), sync, 4);
        bridge = new FakePlatformBridge();
        spatialIndex = new PlayerSpatialIndex(bridge, engine, Logger.getLogger("OwnerTest"));
        frameCoordinator = new PacketFrameCoordinator(bridge, engine, spatialIndex, Logger.getLogger("OwnerTest"));
        manager = new VirtualEntityManager(
                bridge, engine, spatialIndex, frameCoordinator, new ClientProtocolGate(),
                100, ExecutionMode.VIRTUAL
        );
    }

    @AfterEach
    void tearDown() {
        manager.despawnAll();
        frameCoordinator.clearAllPipelines();
        spatialIndex.shutdown();
        engine.close();
        sync.close();
    }

    private VirtualArmorStandEntity stand(int x) {
        return manager.createArmorStand(ScopeId.RUNTIME, EntityPosition.of(world, x, 64, 0), ArmorStandState.DEFAULT);
    }

    private VirtualArmorStandEntity stand(int x, ScopeId owner) {
        return manager.createArmorStand(owner, EntityPosition.of(world, x, 64, 0), ArmorStandState.DEFAULT);
    }

    private UUID viewer() {
        return UUID.randomUUID();
    }

    private void setViewers(UUID... viewers) {
        Map<UUID, PlayerSnapshot> snapshot = new java.util.HashMap<>();
        for (UUID v : viewers) {
            snapshot.put(v, new PlayerSnapshot(v, world, 0, 64, 0, bridge.createHandle(v)));
        }
        spatialIndex.setSnapshot(snapshot);
    }

    private long spawnCount(UUID viewer) {
        return bridge.flattenedPacketsFor(viewer).stream().filter(p -> p.kind().equals("SPAWN_AS")).count();
    }

    @Test
    void destroysOnlyOwnedEntitiesWithOneRemovePerViewerAndCleansState() throws Exception {
        UUID v1 = viewer();
        UUID v2 = viewer();
        setViewers(v1, v2);
        ScopeId ownerA = ScopeId.next("t");
        ScopeId ownerB = ScopeId.next("t");

        List<VirtualArmorStandEntity> mine = new ArrayList<>();
        List<VirtualArmorStandEntity> others = new ArrayList<>();
        for (int i = 0; i < 3; i++) {
            mine.add(stand(i, ownerA));
        }
        others.add(stand(10, ownerB));
        others.add(stand(11));
        List<VirtualArmorStandEntity> everything = new ArrayList<>(mine);
        everything.addAll(others);
        for (VirtualArmorStandEntity e : everything) {
            e.addViewer(v1);
            e.addViewer(v2);
        }
        awaitCondition(() -> spawnCount(v1) == 5 && spawnCount(v2) == 5, 3000);
        bridge.clearDeliveries();

        assertEquals(3, manager.destroyOwnedBy(ownerA));
        awaitCondition(() -> bridge.flattenedPacketsFor(v1).size() == 1 && bridge.flattenedPacketsFor(v2).size() == 1, 3000);
        Thread.sleep(100);

        Set<Integer> expected = new HashSet<>();
        mine.forEach(e -> expected.add(e.entityId()));
        for (UUID v : List.of(v1, v2)) {
            List<FakePlatformBridge.PacketRecord> packets = bridge.flattenedPacketsFor(v);
            assertEquals(1, packets.size());
            assertEquals("REMOVE", packets.get(0).kind());
            Set<Integer> removed = new HashSet<>();
            for (int id : (int[]) packets.get(0).detail()) {
                removed.add(id);
            }
            assertEquals(expected, removed);
        }
        assertEquals(2, manager.activeCount());
        for (VirtualArmorStandEntity e : mine) {
            assertTrue(e.isDestroyed());
            assertTrue(e.renderedViewers().isEmpty());
            assertTrue(e.logicalViewers().isEmpty());
        }
        for (VirtualArmorStandEntity e : others) {
            assertFalse(e.isDestroyed());
            assertTrue(e.isRenderedFor(v1));
            assertTrue(e.isRenderedFor(v2));
        }
        assertEquals(0, manager.destroyOwnedBy(ownerA));

        // Disconnect cleanup of the survivors leaves nothing behind.
        manager.handlePlayerQuit(v1);
        manager.handlePlayerQuit(v2);
        for (VirtualArmorStandEntity e : others) {
            assertTrue(e.logicalViewers().isEmpty());
        }
    }

    @Test
    void destroyOwnedByIgnoresEntitiesDestroyedEarlier() {
        ScopeId owner = ScopeId.next("t");
        VirtualArmorStandEntity a = stand(0, owner);
        stand(1, owner);
        a.destroy();
        assertEquals(1, manager.destroyOwnedBy(owner));
        assertEquals(0, manager.activeCount());
    }

    @Test
    void ownerIsSetAtCreationAndTransfersOnlyFromTheExpectedOwner() {
        ScopeId a = ScopeId.next("t");
        ScopeId b = ScopeId.next("t");
        VirtualArmorStandEntity entity = stand(0);
        assertSame(ScopeId.RUNTIME, entity.owner());
        assertSame(a, stand(1, a).owner());
        assertFalse(entity.transferOwner(a, b), "the expected owner does not match");
        assertTrue(entity.transferOwner(ScopeId.RUNTIME, a));
        assertFalse(entity.transferOwner(ScopeId.RUNTIME, b), "already moved on");
        assertSame(a, entity.owner());
    }

    @Test
    void concurrentChurnWhileDestroyingOwnerLeavesNoLeaks() throws Exception {
        UUID v = viewer();
        setViewers(v);
        ScopeId owner = ScopeId.next("t");
        int workers = 4;
        int perWorker = 400;
        ExecutorService pool = Executors.newFixedThreadPool(workers + 1);
        CountDownLatch start = new CountDownLatch(1);
        List<Future<?>> futures = new ArrayList<>();
        List<VirtualArmorStandEntity> unowned = java.util.Collections.synchronizedList(new ArrayList<>());
        for (int t = 0; t < workers; t++) {
            futures.add(pool.submit(() -> {
                start.await();
                for (int i = 0; i < perWorker; i++) {
                    VirtualArmorStandEntity e = stand(i % 50, owner);
                    e.addViewer(v);
                    if (i % 3 == 0) {
                        e.destroy();
                    }
                    if (i % 50 == 0) {
                        VirtualArmorStandEntity free = stand(i % 50);
                        free.addViewer(v);
                        unowned.add(free);
                    }
                }
                return null;
            }));
        }
        futures.add(pool.submit(() -> {
            start.await();
            for (int i = 0; i < 200; i++) {
                manager.destroyOwnedBy(owner);
                Thread.yield();
            }
            return null;
        }));
        start.countDown();
        try {
            for (Future<?> f : futures) {
                f.get(60, TimeUnit.SECONDS);
            }
        } finally {
            pool.shutdownNow();
        }
        manager.destroyOwnedBy(owner);
        assertEquals(unowned.size(), manager.activeCount());
        for (VirtualArmorStandEntity e : unowned) {
            assertFalse(e.isDestroyed());
        }
    }

    private static void awaitCondition(java.util.function.BooleanSupplier condition, long timeoutMs) throws InterruptedException {
        long deadline = System.currentTimeMillis() + timeoutMs;
        while (!condition.getAsBoolean() && System.currentTimeMillis() < deadline) {
            Thread.sleep(10);
        }
        assertTrue(condition.getAsBoolean(), "Condition did not become true within " + timeoutMs + "ms");
    }
}
