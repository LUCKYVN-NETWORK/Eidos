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

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

/** Render-budget drain robustness: bounded work per drain and recovery when the delayed start is refused. */
class RenderBudgetDrainTest {

    private static final long AWAIT_MILLIS = 5_000L;

    private FakeSyncDispatcher sync;
    private ResilientExecutionEngine engine;
    private FakePlatformBridge bridge;
    private PlayerSpatialIndex spatialIndex;
    private PacketFrameCoordinator frames;
    private VirtualEntityManager manager;
    private final AtomicInteger delayedStartsToRefuse = new AtomicInteger();
    private final AtomicInteger delayedStartsRefused = new AtomicInteger();
    private final UUID world = UUID.randomUUID();
    private final Map<UUID, PlayerSnapshot> snapshot = new HashMap<>();

    @BeforeEach
    void setUp() {
        Logger log = Logger.getLogger("RenderBudgetDrainTest");
        sync = new FakeSyncDispatcher();
        engine = new ResilientExecutionEngine(log, sync, 4);
        bridge = new FakePlatformBridge();
        spatialIndex = new PlayerSpatialIndex(bridge, engine, log);
        frames = new PacketFrameCoordinator(bridge, engine, spatialIndex, log);
        manager = new VirtualEntityManager(bridge, refusingDelayedStarts(engine), spatialIndex, frames,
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

    /** Executor that settles the next requested delayed async tasks as failed instead of scheduling them. */
    private EngineExecutor refusingDelayedStarts(EngineExecutor delegate) {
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

    private VirtualArmorStandEntity stand(double x) {
        return manager.createArmorStand(ScopeId.RUNTIME, EntityPosition.of(world, x, 64, 0), ArmorStandState.DEFAULT);
    }

    private static void await(long millis, String what, BooleanSupplier condition) {
        long deadline = System.nanoTime() + millis * 1_000_000L;
        while (System.nanoTime() < deadline) {
            if (condition.getAsBoolean()) {
                return;
            }
            try {
                Thread.sleep(2);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                fail("interrupted while waiting for: " + what);
            }
        }
        fail("timed out after " + millis + " ms waiting for: " + what);
    }

    private long moveCount(UUID viewer, int entityId) {
        return bridge.flattenedPacketsFor(viewer).stream()
                .filter(r -> r.entityId() == entityId && (r.kind().equals("REL_MOVE") || r.kind().equals("POS_SYNC")))
                .count();
    }

    @Test
    void drainClosesItsFrameWhileMovesKeepMarkingTheViewerDirty() throws Exception {
        UUID viewer = viewerAtOrigin();
        List<VirtualArmorStandEntity> crowd = new ArrayList<>();
        for (int i = 0; i < 300; i++) {
            VirtualArmorStandEntity e = stand(1 + i * 0.01);
            e.addViewer(viewer);
            crowd.add(e);
        }
        VirtualArmorStandEntity moving = crowd.get(0);
        await(AWAIT_MILLIS, "crowd rendered", () -> crowd.stream().allMatch(e -> e.isRenderedFor(viewer)));

        AtomicBoolean stop = new AtomicBoolean();
        List<Thread> hammers = new ArrayList<>();
        for (int t = 0; t < 4; t++) {
            int offset = t;
            Thread hammer = new Thread(() -> {
                long i = offset;
                while (!stop.get()) {
                    moving.setPosition(EntityPosition.of(world, 1 + (i++ % 1000) * 0.001, 64, 0));
                }
            }, "position-hammer-" + t);
            hammer.setDaemon(true);
            hammers.add(hammer);
            hammer.start();
        }
        try {
            Thread.sleep(150); // let the hammering reach steady state
            long movesBefore = moveCount(viewer, moving.entityId());
            VirtualArmorStandEntity late = stand(0.5);
            late.addViewer(viewer);

            // Its spawn is recorded by a drain pass and delivered only when that drain's frame closes; the bound is
            // generous because the hammering threads saturate the CPU and queue work on the viewer pipeline.
            await(3_000, "frame of the drain pass closes and delivers the new entity", () -> late.isRenderedFor(viewer));
            await(3_000, "new entity spawn reaches the client", () -> bridge.flattenedPacketsFor(viewer).stream()
                    .anyMatch(r -> r.kind().equals("SPAWN_AS") && r.entityId() == late.entityId()));
            await(3_000, "moves are delivered while positions keep changing",
                    () -> moveCount(viewer, moving.entityId()) > movesBefore);
        } finally {
            stop.set(true);
            for (Thread hammer : hammers) {
                hammer.join(2_000);
            }
        }
    }

    @Test
    void refusedDelayedStartDoesNotStopLaterDrains() throws Exception {
        UUID viewer = viewerAtOrigin();
        VirtualArmorStandEntity first = stand(1);
        first.addViewer(viewer);
        await(AWAIT_MILLIS, "first entity rendered", () -> first.isRenderedFor(viewer));

        // A mark within 50 ms of the previous drain start takes the delayed path; refuse that start.
        List<VirtualArmorStandEntity> created = new ArrayList<>();
        for (int attempt = 0; attempt < 200 && delayedStartsRefused.get() == 0; attempt++) {
            delayedStartsToRefuse.set(1);
            VirtualArmorStandEntity e = stand(2 + attempt);
            created.add(e);
            e.addViewer(viewer);
            Thread.sleep(1);
            if (delayedStartsRefused.get() == 0) {
                await(AWAIT_MILLIS, "drain for attempt " + attempt, () -> e.isRenderedFor(viewer));
            }
        }
        assertTrue(delayedStartsRefused.get() > 0, "no mark reached the delayed start path");

        Thread.sleep(120); // past the drain interval, so the next mark starts directly
        VirtualArmorStandEntity next = stand(0.5);
        next.addViewer(viewer);

        await(AWAIT_MILLIS, "a later mark still starts a drain", () -> next.isRenderedFor(viewer));
        await(AWAIT_MILLIS, "every entity of the viewer is rendered by that drain",
                () -> created.stream().allMatch(e -> e.isRenderedFor(viewer)));
    }
}
