package me.stella.eidos.runtime;

import me.stella.eidos.api.ScopeId;
import me.stella.eidos.execution.contract.EngineExecutor;
import me.stella.eidos.execution.contract.ExecutionMode;
import me.stella.eidos.execution.contract.TaskHandle;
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
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

/** Unframed removes are owed to the shared drain and leave as one remove packet per viewer. */
class RemoveBatchingTest {

    private static final long AWAIT_MILLIS = 5_000L;

    private FakeSyncDispatcher sync;
    private ResilientExecutionEngine engine;
    private FakePlatformBridge bridge;
    private PlayerSpatialIndex spatialIndex;
    private PacketFrameCoordinator frames;
    private VirtualEntityManager manager;
    private final AtomicInteger delayedStartsToRefuse = new AtomicInteger();
    private final AtomicInteger delayedStartsRefused = new AtomicInteger();
    private final AtomicInteger directStartsToRefuse = new AtomicInteger();
    private final AtomicInteger directStartsRefused = new AtomicInteger();
    private final UUID world = UUID.randomUUID();
    private final Map<UUID, PlayerSnapshot> snapshot = new HashMap<>();

    @BeforeEach
    void setUp() {
        Logger log = Logger.getLogger("RemoveBatchingTest");
        sync = new FakeSyncDispatcher();
        engine = new ResilientExecutionEngine(log, sync, 4);
        bridge = new FakePlatformBridge();
        spatialIndex = new PlayerSpatialIndex(bridge, engine, log);
        frames = new PacketFrameCoordinator(bridge, engine, spatialIndex, log);
        manager = new VirtualEntityManager(bridge, refusingStarts(engine), spatialIndex, frames,
                new ClientProtocolGate(), 1_000, ExecutionMode.VIRTUAL);
    }

    @AfterEach
    void tearDown() {
        manager.despawnAll();
        frames.clearAllPipelines();
        spatialIndex.shutdown();
        engine.close();
        sync.close();
    }

    /** Executor that refuses the next requested drain starts, delayed or direct, as a closing engine would. */
    private EngineExecutor refusingStarts(EngineExecutor delegate) {
        return (EngineExecutor) Proxy.newProxyInstance(EngineExecutor.class.getClassLoader(),
                new Class<?>[]{EngineExecutor.class}, (proxy, method, args) -> {
                    if (method.getName().equals("schedule") && args.length == 3 && args[0] == ExecutionMode.ASYNC
                            && args[1] instanceof Duration && args[2] instanceof Runnable
                            && delayedStartsToRefuse.getAndUpdate(n -> n > 0 ? n - 1 : 0) > 0) {
                        delayedStartsRefused.incrementAndGet();
                        CompletableFuture<Void> failed = new CompletableFuture<>();
                        failed.completeExceptionally(new IllegalStateException("delayed start refused"));
                        return TaskHandle.completed(failed);
                    }
                    if (method.getName().equals("tryExecute") && args.length == 2 && args[0] == ExecutionMode.ASYNC
                            && directStartsToRefuse.getAndUpdate(n -> n > 0 ? n - 1 : 0) > 0) {
                        directStartsRefused.incrementAndGet();
                        return false;
                    }
                    try {
                        return method.invoke(delegate, args);
                    } catch (InvocationTargetException e) {
                        throw e.getCause();
                    }
                });
    }

    private UUID viewerAtOrigin() {
        UUID v = UUID.randomUUID();
        snapshot.put(v, new PlayerSnapshot(v, world, 0, 64, 0, bridge.createHandle(v)));
        spatialIndex.setSnapshot(new HashMap<>(snapshot));
        return v;
    }

    private VirtualArmorStandEntity stand(double x, UUID... viewers) {
        VirtualArmorStandEntity e = manager.createArmorStand(ScopeId.RUNTIME, EntityPosition.of(world, x, 64, 0), ArmorStandState.DEFAULT);
        for (UUID v : viewers) {
            e.addViewer(v);
        }
        return e;
    }

    private List<VirtualArmorStandEntity> crowd(int count, UUID... viewers) {
        List<VirtualArmorStandEntity> crowd = new ArrayList<>();
        for (int i = 0; i < count; i++) {
            crowd.add(stand(1 + i * 0.1, viewers));
        }
        await(AWAIT_MILLIS, "crowd rendered", () -> crowd.stream().allMatch(
                e -> java.util.Arrays.stream(viewers).allMatch(e::isRenderedFor)));
        // Past the drain that rendered them; a fresh drain has just started, so what a test queues next waits for
        // the following one and a loop of calls lands in a single drain.
        sleep(80);
        manager.markBudgetDirty(viewers[0]);
        sleep(10);
        bridge.clearDeliveries();
        return crowd;
    }

    private static void sleep(long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            fail("interrupted");
        }
    }

    private static void await(long millis, String what, BooleanSupplier condition) {
        long deadline = System.nanoTime() + millis * 1_000_000L;
        while (System.nanoTime() < deadline) {
            if (condition.getAsBoolean()) {
                return;
            }
            sleep(2);
        }
        fail("timed out after " + millis + " ms waiting for: " + what);
    }

    private List<FakePlatformBridge.PacketRecord> removes(UUID viewer) {
        return bridge.flattenedPacketsFor(viewer).stream().filter(r -> r.kind().equals("REMOVE")).toList();
    }

    private Set<Integer> removedIds(UUID viewer) {
        Set<Integer> ids = new HashSet<>();
        for (FakePlatformBridge.PacketRecord r : removes(viewer)) {
            for (int id : (int[]) r.detail()) {
                ids.add(id);
            }
        }
        return ids;
    }

    private Set<Integer> idsOf(List<VirtualArmorStandEntity> entities) {
        Set<Integer> ids = new HashSet<>();
        entities.forEach(e -> ids.add(e.entityId()));
        return ids;
    }

    private int pendingEntries() throws Exception {
        int total = 0;
        for (String name : new String[]{"pendingRemoves", "pendingDespawns"}) {
            Field field = VirtualEntityManager.class.getDeclaredField(name);
            field.setAccessible(true);
            total += ((Map<?, ?>) field.get(manager)).size();
        }
        return total;
    }

    @Test
    void destroyLoopSendsOneRemoveNamingEveryIdInOneDelivery() {
        UUID viewer = viewerAtOrigin();
        List<VirtualArmorStandEntity> crowd = crowd(12, viewer);

        crowd.forEach(VirtualArmorStandEntity::destroy);

        await(AWAIT_MILLIS, "remove delivered", () -> removedIds(viewer).size() == crowd.size());
        sleep(150);
        assertEquals(idsOf(crowd), removedIds(viewer));
        assertEquals(1, removes(viewer).size(), "one remove packet for the whole loop");
        assertEquals(1, bridge.packetsFor(viewer).size(), "one send for the whole loop");
    }

    @Test
    void removeViewerLoopSendsOneRemoveNamingEveryId() {
        UUID viewer = viewerAtOrigin();
        List<VirtualArmorStandEntity> crowd = crowd(12, viewer);

        crowd.forEach(e -> e.removeViewer(viewer));

        await(AWAIT_MILLIS, "remove delivered", () -> removedIds(viewer).size() == crowd.size());
        sleep(150);
        assertEquals(idsOf(crowd), removedIds(viewer));
        assertEquals(1, removes(viewer).size(), "one remove packet for the whole loop");
        assertEquals(1, bridge.packetsFor(viewer).size(), "one send for the whole loop");
        assertTrue(crowd.stream().noneMatch(e -> e.isRenderedFor(viewer)));
    }

    @Test
    void sharedRemoveListIsCoalescedOnceAcrossIdenticalViewers() {
        UUID[] viewers = new UUID[8];
        for (int i = 0; i < viewers.length; i++) {
            viewers[i] = viewerAtOrigin();
        }
        List<VirtualArmorStandEntity> crowd = crowd(6, viewers);
        long coalesceBefore = bridge.coalesceCalls();

        crowd.forEach(VirtualArmorStandEntity::destroy);

        await(AWAIT_MILLIS, "every viewer received the remove",
                () -> java.util.Arrays.stream(viewers).allMatch(v -> removedIds(v).size() == crowd.size()));
        sleep(150);
        assertEquals(1, bridge.coalesceCalls() - coalesceBefore, "one coalesce for the shared remove list");
        Object first = bridge.packetsFor(viewers[0]).get(0);
        for (UUID v : viewers) {
            assertEquals(1, bridge.packetsFor(v).size());
            assertSame(first, bridge.packetsFor(v).get(0), "identical viewers share one packet instance");
        }
    }

    @Test
    void shutdownSendsRemovesStillOwedToViewers() {
        UUID viewer = viewerAtOrigin();
        List<VirtualArmorStandEntity> crowd = crowd(10, viewer);
        List<VirtualArmorStandEntity> doomed = crowd.subList(0, 6);

        doomed.forEach(VirtualArmorStandEntity::destroy);
        manager.despawnAll();

        // Sent on the calling thread: no drain or pipeline is needed for it to reach the connection.
        assertEquals(idsOf(crowd), removedIds(viewer));
        sleep(150);
        assertEquals(1, removes(viewer).size(), "owed and remaining ids leave in one packet, nothing twice");
    }

    @Test
    void ownerTeardownSendsRemovesStillOwedToViewers() {
        UUID viewer = viewerAtOrigin();
        List<VirtualArmorStandEntity> crowd = crowd(10, viewer);
        ScopeId owner = ScopeId.next("t");
        List<VirtualArmorStandEntity> doomed = crowd.subList(0, 6);
        List<VirtualArmorStandEntity> owned = crowd.subList(6, 10);
        owned.forEach(e -> assertTrue(e.transferOwner(ScopeId.RUNTIME, owner)));

        doomed.forEach(VirtualArmorStandEntity::destroy);
        manager.destroyOwnedBy(owner, true);

        assertEquals(idsOf(crowd), removedIds(viewer));
        sleep(150);
        assertEquals(1, removes(viewer).size(), "owed and owned ids leave in one packet, nothing twice");
    }

    @Test
    void refusedDelayedStartKeepsOwedRemoves() throws Exception {
        UUID viewer = viewerAtOrigin();
        List<VirtualArmorStandEntity> crowd = crowd(5, viewer);

        // crowd() leaves a drain that started moments ago, so the next request takes the delayed path; refuse it.
        delayedStartsToRefuse.set(1_000);
        crowd.forEach(VirtualArmorStandEntity::destroy);
        assertTrue(delayedStartsRefused.get() > 0, "the removes were requested through the delayed start");
        sleep(120);
        assertTrue(removedIds(viewer).isEmpty(), "nothing drained while the start was refused");

        delayedStartsToRefuse.set(0);
        directStartsToRefuse.set(0);
        manager.markBudgetDirty(viewer);
        await(AWAIT_MILLIS, "a later drain sends the owed removes", () -> removedIds(viewer).size() == crowd.size());
        assertEquals(0, pendingEntries());
    }

    @Test
    void refusedDirectStartKeepsOwedRemoves() throws Exception {
        UUID viewer = viewerAtOrigin();
        List<VirtualArmorStandEntity> crowd = crowd(5, viewer);

        sleep(80); // past the drain interval: the next request starts directly
        directStartsToRefuse.set(1_000);
        crowd.forEach(VirtualArmorStandEntity::destroy);
        assertTrue(directStartsRefused.get() > 0, "the removes were requested through the direct start");
        sleep(120);
        assertTrue(removedIds(viewer).isEmpty(), "nothing drained while the start was refused");

        delayedStartsToRefuse.set(0);
        directStartsToRefuse.set(0);
        manager.markBudgetDirty(viewer);
        await(AWAIT_MILLIS, "a later drain sends the owed removes", () -> removedIds(viewer).size() == crowd.size());
        assertEquals(0, pendingEntries());
    }

    @Test
    void quitDropsOwedRemovesAndDespawnsAndLeavesNoEntries() throws Exception {
        UUID leaver = viewerAtOrigin();
        UUID stayer = viewerAtOrigin();
        List<VirtualArmorStandEntity> crowd = crowd(6, leaver, stayer);

        crowd.get(0).destroy();
        crowd.get(1).destroy();
        crowd.get(2).removeViewer(leaver);
        crowd.get(3).removeViewer(leaver);
        assertTrue(pendingEntries() > 0);

                // The spatial index still knows the viewer, so only the quit cleanup keeps the owed packets from it.
manager.handlePlayerQuit(leaver);

        await(AWAIT_MILLIS, "stayer receives the removes", () -> removedIds(stayer).size() == 2);
        sleep(150);
        assertEquals(0, pendingEntries());
        assertTrue(removedIds(leaver).isEmpty(), "a viewer that quit is sent nothing");
    }

    @Test
    void destroyRacingQuitLeavesAtMostOneStaleEntryThatTheNextDrainDrops() throws Exception {
        UUID leaver = viewerAtOrigin();
        UUID stayer = viewerAtOrigin();
        List<VirtualArmorStandEntity> crowd = crowd(3, leaver, stayer);

        manager.handlePlayerQuit(leaver);
        snapshot.remove(leaver);
        spatialIndex.setSnapshot(new HashMap<>(snapshot));
        // The destroy had already read the leaver as a rendered viewer when the quit ran.
        manager.queueRemoves(List.of(leaver), crowd.get(0).entityId());
        manager.queueDespawn(leaver, crowd.get(1));

        await(AWAIT_MILLIS, "next drain drops the stale entries", () -> {
            try {
                return pendingEntries() == 0;
            } catch (Exception e) {
                throw new IllegalStateException(e);
            }
        });
        sleep(100);
        assertTrue(removedIds(leaver).isEmpty());
    }

    @Test
    void movedThenDestroyedEntityIsNeverMovedAfterItsRemove() {
        UUID viewer = viewerAtOrigin();
        for (int round = 0; round < 25; round++) {
            VirtualArmorStandEntity e = stand(2, viewer);
            await(AWAIT_MILLIS, "rendered", () -> e.isRenderedFor(viewer));
            e.setPosition(EntityPosition.of(world, 3, 64, 0));
            e.setPosition(EntityPosition.of(world, 4, 64, 0));
            e.destroy();
            await(AWAIT_MILLIS, "remove delivered", () -> removedIds(viewer).contains(e.entityId()));
            sleep(60);
            boolean removed = false;
            for (FakePlatformBridge.PacketRecord r : bridge.flattenedPacketsFor(viewer)) {
                if (r.kind().equals("REMOVE") && java.util.Arrays.stream((int[]) r.detail()).anyMatch(id -> id == e.entityId())) {
                    removed = true;
                } else if (removed && r.entityId() == e.entityId()) {
                    fail("packet " + r.kind() + " for entity " + e.entityId() + " after its remove (round " + round + ")");
                }
            }
        }
    }

    @Test
    void worldChangeWithOwedRemovesDrainsAndRespawnsTheRest() throws Exception {
        UUID viewer = viewerAtOrigin();
        List<VirtualArmorStandEntity> crowd = crowd(6, viewer);

        crowd.get(0).destroy();
        crowd.get(1).removeViewer(viewer);
        manager.handlePlayerWorldOrRespawn(viewer);

        List<VirtualArmorStandEntity> remaining = crowd.subList(2, 6);
        await(AWAIT_MILLIS, "remaining entities are rendered again", () -> remaining.stream().allMatch(e -> e.isRenderedFor(viewer)));
        sleep(150);
        assertEquals(0, pendingEntries());
        assertFalse(crowd.get(0).isRenderedFor(viewer));
        assertFalse(crowd.get(1).isRenderedFor(viewer));
    }
}
