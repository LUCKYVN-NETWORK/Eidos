package me.stella.eidos.performance;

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
import java.util.Map;
import java.util.UUID;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.fail;

/**
 * Packets a viewer receives when the server main thread adds 20 viewers to 200 entities, or destroys the entities in
 * a loop, with a view limit of 50. The drain is never primed: the first change after a quiet period must not
 * start a drain that sees only part of the main thread's changes.
 */
class MainThreadBatchingBenchmarkTest {

    private static final int ENTITIES = 200;
    private static final int VIEWERS = 20;
    private static final int VIEW_LIMIT = 50;

    private FakeSyncDispatcher sync;
    private ResilientExecutionEngine engine;
    private FakePlatformBridge bridge;
    private PlayerSpatialIndex spatialIndex;
    private PacketFrameCoordinator frameCoordinator;
    private VirtualEntityManager manager;
    private final UUID world = UUID.randomUUID();
    private final List<UUID> viewers = new ArrayList<>();
    private final List<VirtualArmorStandEntity> stands = new ArrayList<>();

    @BeforeEach
    void setUp() {
        Logger log = Logger.getLogger("MainThreadBatchingBenchmarkTest");
        sync = new FakeSyncDispatcher();
        engine = new ResilientExecutionEngine(log, sync, 8);
        bridge = new FakePlatformBridge();
        spatialIndex = new PlayerSpatialIndex(bridge, engine, log);
        frameCoordinator = new PacketFrameCoordinator(bridge, engine, spatialIndex, log);
        manager = new VirtualEntityManager(bridge, engine, spatialIndex, frameCoordinator, new ClientProtocolGate(),
                VIEW_LIMIT, ExecutionMode.VIRTUAL);
        manager.enableTickAlignedDrains();
        Map<UUID, PlayerSnapshot> snapshot = new HashMap<>();
        java.util.Random random = new java.util.Random(42);
        for (int i = 0; i < VIEWERS; i++) {
            UUID v = UUID.randomUUID();
            viewers.add(v);
            snapshot.put(v, new PlayerSnapshot(v, world, random.nextDouble() * 16 - 8, 64, random.nextDouble() * 16 - 8,
                    bridge.createHandle(v)));
        }
        spatialIndex.setSnapshot(snapshot);
        for (int i = 0; i < ENTITIES; i++) {
            double radius = 4 + (i % 9);
            double angle = i * 0.37;
            stands.add(manager.createArmorStand(ScopeId.RUNTIME, 
                    EntityPosition.of(world, Math.cos(angle) * radius, 64 + (i % 5) * 0.5, Math.sin(angle) * radius),
                    ArmorStandState.DEFAULT));
        }
    }

    @AfterEach
    void tearDown() {
        manager.despawnAll();
        frameCoordinator.clearAllPipelines();
        spatialIndex.shutdown();
        engine.close();
        sync.close();
    }

    /** Runs {@code work} on the thread the executor treats as the main thread, then ends the tick. */
    private void onMainThread(Runnable work) {
        sync.runSync(work).join();
        endTick();
    }

    private void endTick() {
        manager.onTickEnd();
    }

    private static void sleep(long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            fail("interrupted");
        }
    }

    /** Waits until no delivery has arrived for 400 ms. */
    private void settle() {
        int last = -1;
        long stableSince = System.nanoTime();
        long deadline = System.nanoTime() + 10_000_000_000L;
        while (System.nanoTime() < deadline) {
            int now = bridge.deliveries().size();
            if (now != last) {
                last = now;
                stableSince = System.nanoTime();
            } else if (System.nanoTime() - stableSince > 400_000_000L) {
                return;
            }
            sleep(10);
        }
        fail("output never settled");
    }

    private void addAllViewers() {
        onMainThread(() -> {
            for (VirtualArmorStandEntity stand : stands) {
                for (UUID v : viewers) {
                    stand.addViewer(v);
                }
            }
        });
    }

    private long count(UUID viewer, String kind) {
        return bridge.flattenedPacketsFor(viewer).stream().filter(p -> p.kind().equals(kind)).count();
    }

    private long removedIds(UUID viewer) {
        return bridge.flattenedPacketsFor(viewer).stream().filter(p -> p.kind().equals("REMOVE"))
                .mapToLong(p -> ((int[]) p.detail()).length).sum();
    }

    @Test
    void addViewersFromTheMainThreadSpawnsExactlyTheViewLimit() {
        addAllViewers();
        settle();

        double spawns = 0;
        double removes = 0;
        for (UUID v : viewers) {
            spawns += count(v, "SPAWN_AS");
            removes += removedIds(v);
        }
        System.out.printf("[MainThreadBatching] add viewers: per viewer spawns %.1f, removed ids %.1f%n",
                spawns / VIEWERS, removes / VIEWERS);
        for (UUID v : viewers) {
            assertEquals(VIEW_LIMIT, count(v, "SPAWN_AS"), "one spawn per rendered entity");
            assertEquals(0, removedIds(v), "nothing is spawned only to be removed again");
        }
    }

    @Test
    void destroyLoopOnTheMainThreadSendsOneRemovePacket() {
        addAllViewers();
        settle();
        sleep(120);
        bridge.clearDeliveries();

        onMainThread(() -> stands.forEach(VirtualArmorStandEntity::destroy));
        settle();

        double packets = 0;
        for (UUID v : viewers) {
            packets += count(v, "REMOVE");
        }
        System.out.printf("[MainThreadBatching] destroy loop: per viewer remove packets %.1f%n", packets / VIEWERS);
        for (UUID v : viewers) {
            assertEquals(1, count(v, "REMOVE"), "one remove packet for the whole loop");
            assertEquals(VIEW_LIMIT, removedIds(v));
        }
    }
}
