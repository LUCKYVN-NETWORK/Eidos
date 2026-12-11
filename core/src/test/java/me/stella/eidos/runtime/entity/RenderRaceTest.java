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
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BooleanSupplier;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

/**
 * A viewer that is wanted again while an earlier despawn or abandoned spawn is still in flight must end with the
 * entity on its client, even though the competing operations are recorded and assembled on different threads and
 * frames. Each test forces one interleaving deterministically.
 */
class RenderRaceTest {

    private static final long AWAIT_MILLIS = 3_000L;
    private static final long HOLD_MILLIS = 300L;

    private FakeSyncDispatcher sync;
    private ResilientExecutionEngine engine;
    private FakePlatformBridge bridge;
    private PlayerSpatialIndex spatialIndex;
    private PacketFrameCoordinator frames;
    private VirtualEntityManager manager;
    private final UUID world = UUID.randomUUID();
    private final Map<UUID, PlayerSnapshot> snapshot = new HashMap<>();

    @BeforeEach
    void setUp() {
        Logger log = Logger.getLogger("RenderRaceTest");
        sync = new FakeSyncDispatcher();
        engine = new ResilientExecutionEngine(log, sync, 4);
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

    private UUID viewer() {
        UUID v = UUID.randomUUID();
        snapshot.put(v, new PlayerSnapshot(v, world, 0, 64, 0, bridge.createHandle(v)));
        spatialIndex.setSnapshot(new HashMap<>(snapshot));
        return v;
    }

    private VirtualArmorStandEntity renderedStand(UUID viewer) throws InterruptedException {
        VirtualArmorStandEntity e = manager.createArmorStand(ScopeId.RUNTIME, EntityPosition.of(world, 3, 64, 0), ArmorStandState.DEFAULT);
        e.addViewer(viewer);
        await("initial spawn", () -> e.isRenderedFor(viewer));
        Thread.sleep(150); // let the budget drain that rendered it finish
        return e;
    }

    /** True when the viewer's last lifecycle packet for the entity is a spawn: the client shows the entity. */
    private boolean clientShows(UUID viewer, VirtualArmorStandEntity e) {
        boolean shown = false;
        for (FakePlatformBridge.PacketRecord record : bridge.flattenedPacketsFor(viewer)) {
            if (record.kind().equals("SPAWN_AS") && record.entityId() == e.entityId()) {
                shown = true;
            } else if (record.kind().equals("REMOVE")) {
                for (int id : (int[]) record.detail()) {
                    if (id == e.entityId()) {
                        shown = false;
                    }
                }
            }
        }
        return shown;
    }

    private static void await(String what, BooleanSupplier condition) {
        long deadline = System.nanoTime() + AWAIT_MILLIS * 1_000_000L;
        while (System.nanoTime() < deadline) {
            if (condition.getAsBoolean()) {
                return;
            }
            try {
                Thread.sleep(5);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                fail("interrupted while waiting for: " + what);
            }
        }
        fail("timed out after " + AWAIT_MILLIS + " ms waiting for: " + what);
    }

    private static void holds(String what, BooleanSupplier condition) throws InterruptedException {
        long deadline = System.nanoTime() + HOLD_MILLIS * 1_000_000L;
        while (System.nanoTime() < deadline) {
            if (!condition.getAsBoolean()) {
                fail("condition stopped holding: " + what);
            }
            Thread.sleep(5);
        }
    }

    private static void awaitLatch(CountDownLatch latch, String what) throws InterruptedException {
        assertTrue(latch.await(AWAIT_MILLIS, TimeUnit.MILLISECONDS), "timed out waiting for: " + what);
    }

    private void expectShownAndRendered(UUID v, VirtualArmorStandEntity e) throws InterruptedException {
        await("entity rendered again for the wanted viewer", () -> e.isRenderedFor(v) && clientShows(v, e));
        holds("entity stays desired, rendered and on the client",
                () -> e.isDesiredFor(v) && e.isRenderedFor(v) && clientShows(v, e));
    }

    @Test
    void despawnRecordedInFrameThenReAddOnAnotherThreadKeepsEntity() throws Exception {
        UUID v = viewer();
        VirtualArmorStandEntity e = renderedStand(v);
        CountDownLatch recorded = new CountDownLatch(1);
        CountDownLatch closeFrame = new CountDownLatch(1);
        Thread framed = new Thread(() -> {
            try (PacketFrame frame = frames.openFrame()) {
                e.despawnFor(v);
                recorded.countDown();
                closeFrame.await();
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
            }
        }, "frame-owner");
        framed.start();
        awaitLatch(recorded, "despawn recorded in the open frame");

        e.spawnFor(v); // no frame on this thread: queued on the viewer pipeline, skipped while still rendered
        CountDownLatch spawnTaskRan = new CountDownLatch(1);
        frames.pipelineFor(v).schedule(spawnTaskRan::countDown);
        awaitLatch(spawnTaskRan, "spawn task drained from the pipeline");
        closeFrame.countDown();
        framed.join();

        expectShownAndRendered(v, e);
    }

    @Test
    void despawnAssembledAfterReAddInLaterFrameKeepsEntity() throws Exception {
        UUID v = viewer();
        VirtualArmorStandEntity e = renderedStand(v);
        CountDownLatch blockerEntered = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        Thread first = new Thread(() -> {
            try (PacketFrame frame = frames.openFrame()) {
                frames.addOrdered(List.of(v), () -> {
                    blockerEntered.countDown();
                    try {
                        release.await();
                    } catch (InterruptedException interrupted) {
                        Thread.currentThread().interrupt();
                    }
                    return List.of();
                });
                e.despawnFor(v);
            }
        }, "first-frame");
        first.start();
        first.join();
        awaitLatch(blockerEntered, "first frame assembling");

        // The second frame is closed and assembled while the first frame's despawn is still waiting behind the blocker.
        CountDownLatch assembled = new CountDownLatch(1);
        try (PacketFrame frame = frames.openFrame()) {
            e.spawnFor(v);
            frames.addOrdered(List.of(v), () -> {
                assembled.countDown();
                return List.of();
            });
        }
        awaitLatch(assembled, "second frame assembled");
        release.countDown();

        expectShownAndRendered(v, e);
    }

    @Test
    void transientReAddFollowedByDespawnEndsRemoved() throws Exception {
        UUID v = viewer();
        VirtualArmorStandEntity e = renderedStand(v);
        CountDownLatch recorded = new CountDownLatch(1);
        CountDownLatch closeFrame = new CountDownLatch(1);
        Thread framed = new Thread(() -> {
            try (PacketFrame frame = frames.openFrame()) {
                e.despawnFor(v);
                recorded.countDown();
                closeFrame.await();
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
            }
        }, "frame-owner");
        framed.start();
        awaitLatch(recorded, "despawn recorded in the open frame");

        e.spawnFor(v);
        e.despawnFor(v);
        CountDownLatch drained = new CountDownLatch(1);
        frames.pipelineFor(v).schedule(drained::countDown);
        awaitLatch(drained, "pipeline drained");
        closeFrame.countDown();
        framed.join();

        await("entity removed from the client", () -> !clientShows(v, e));
        holds("entity stays removed and not desired",
                () -> !clientShows(v, e) && !e.isRenderedFor(v) && !e.isDesiredFor(v));
    }

    @SuppressWarnings("unchecked")
    private boolean indexedForViewer(UUID viewer, VirtualArmorStandEntity e) throws Exception {
        java.lang.reflect.Field f = VirtualEntityManager.class.getDeclaredField("playerLogicalViews");
        f.setAccessible(true);
        java.util.Set<?> set = ((Map<UUID, java.util.Set<?>>) f.get(manager)).get(viewer);
        return set != null && set.contains(e);
    }

    /**
     * A remove that completes between an add's viewer-set update and its index update leaves the add holding a
     * stale "registered" decision; the sync loop must re-read the set and undo it. A single pass would leave the
     * entity indexed for a viewer it no longer has.
     */
    @Test
    void logicalRegistrationRetriesWhenRemoveInterleaves() throws Exception {
        UUID v = viewer();
        VirtualArmorStandEntity e = manager.createArmorStand(ScopeId.RUNTIME, EntityPosition.of(world, 3, 64, 0), ArmorStandState.DEFAULT);
        AtomicBoolean interleaved = new AtomicBoolean();
        e.handshakeHook = point -> {
            if (point.equals("sync") && interleaved.compareAndSet(false, true)) {
                Thread other = new Thread(() -> e.removeViewer(v), "interleaved-remove");
                other.start();
                try {
                    other.join();
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                }
            }
        };
        e.addViewer(v);

        assertTrue(interleaved.get(), "the interleaving point was reached");
        assertTrue(e.logicalViewers().isEmpty(), "the viewer was removed");
        assertTrue(!indexedForViewer(v, e), "the index agrees with the viewer set");
    }

    /**
     * A quit that clears the viewer's state between the spawn's checks and its anchor writes must not leave those
     * writes behind: they would stay on the entity until it is destroyed.
     */
    @Test
    void quitDuringSpawnBuildLeavesNoViewerState() throws Exception {
        UUID v = viewer();
        VirtualArmorStandEntity e = manager.createArmorStand(ScopeId.RUNTIME, EntityPosition.of(world, 3, 64, 0), ArmorStandState.DEFAULT);
        AtomicBoolean quit = new AtomicBoolean();
        e.handshakeHook = point -> {
            if (point.equals("anchoring") && quit.compareAndSet(false, true)) {
                Thread other = new Thread(() -> {
                    snapshot.remove(v);
                    spatialIndex.setSnapshot(new HashMap<>(snapshot));
                    manager.handlePlayerQuit(v);
                }, "interleaved-quit");
                other.start();
                try {
                    other.join();
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                }
            }
        };
        e.addViewer(v);

        await("the quit interleaved with the spawn build", quit::get);
        await("no viewer state is left", () -> e.deliveryStateCount() == 0 && !e.isRenderedFor(v));
        holds("no viewer state comes back", () -> e.deliveryStateCount() == 0 && !e.isRenderedFor(v));
    }

    @Test
    void reAddDuringAbandonedSpawnIsHealed() throws Exception {
        UUID v = viewer();
        VirtualArmorStandEntity e = renderedStand(v);
        e.despawnFor(v);
        await("entity removed", () -> !e.isRenderedFor(v) && !clientShows(v, e));
        Thread.sleep(150);

        AtomicBoolean droppedWant = new AtomicBoolean();
        AtomicBoolean reAdded = new AtomicBoolean();
        e.handshakeHook = point -> {
            if (point.equals("rendered") && droppedWant.compareAndSet(false, true)) {
                e.despawnFor(v); // the spawn is no longer wanted: it will abandon its rendered mark
            } else if (point.equals("abandon") && reAdded.compareAndSet(false, true)) {
                CountDownLatch assembled = new CountDownLatch(1);
                Thread other = new Thread(() -> {
                    try (PacketFrame frame = frames.openFrame()) {
                        e.spawnFor(v); // skipped at assembly: the abandoned spawn still holds the rendered mark
                        frames.addOrdered(List.of(v), () -> {
                            assembled.countDown();
                            return List.of();
                        });
                    }
                }, "re-add");
                other.start();
                try {
                    other.join();
                    assembled.await(AWAIT_MILLIS, TimeUnit.MILLISECONDS);
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                }
            }
        };
        try (PacketFrame frame = frames.openFrame()) {
            e.spawnFor(v);
        }

        await("hook sequence ran", reAdded::get);
        expectShownAndRendered(v, e);
    }
}
