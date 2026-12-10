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
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.BooleanSupplier;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

/**
 * Render-budget cost of many moving entities shared by many viewers, the case a live server showed at
 * 200 entities x 20 viewers: every move re-ranked every viewer's budget on the calling (main) thread.
 * <p>
 * Gates: the calling thread pays O(entities) per tick for moves and O(entities x viewers) for spawning,
 * not a re-rank per call; orbiting entities near the view-limit boundary churn spawn/remove pairs at well under the rate of
 * ranking without a margin (~49/s per viewer; gate 30/s).
 */
class EntityBudgetBenchmarkTest {

    private static final int ENTITIES = 200;
    private static final int VIEWERS = 20;
    private static final int VIEW_LIMIT = 50;
    private static final int TICKS = 40;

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
        Logger log = Logger.getLogger("EntityBudgetBenchmarkTest");
        sync = new FakeSyncDispatcher();
        engine = new ResilientExecutionEngine(log, sync, 8);
        bridge = new FakePlatformBridge();
        spatialIndex = new PlayerSpatialIndex(bridge, engine, log);
        frameCoordinator = new PacketFrameCoordinator(bridge, engine, spatialIndex, log);
        manager = new VirtualEntityManager(bridge, engine, spatialIndex, frameCoordinator, new ClientProtocolGate(),
                VIEW_LIMIT, ExecutionMode.VIRTUAL);
        Map<UUID, PlayerSnapshot> snapshot = new HashMap<>();
        // Scattered around the ring centre like players joining at spawn, so distances change as entities orbit.
        java.util.Random random = new java.util.Random(42);
        for (int i = 0; i < VIEWERS; i++) {
            UUID v = UUID.randomUUID();
            viewers.add(v);
            snapshot.put(v, new PlayerSnapshot(v, world, random.nextDouble() * 16 - 8, 64, random.nextDouble() * 16 - 8,
                    bridge.createHandle(v)));
        }
        spatialIndex.setSnapshot(snapshot);
    }

    @AfterEach
    void tearDown() {
        manager.despawnAll();
        frameCoordinator.clearAllPipelines();
        spatialIndex.shutdown();
        engine.close();
        sync.close();
    }

    /** Entity i on a ring of radius 4..12 around the viewers, as the live benchmark placed them. */
    private EntityPosition position(int i, int tick) {
        double radius = 4 + (i % 9);
        double angle = (i * 0.37) + tick * 0.05;
        return EntityPosition.of(world, Math.cos(angle) * radius, 64 + (i % 5) * 0.5, Math.sin(angle) * radius);
    }

    private long spawnAll() {
        long start = System.nanoTime();
        for (int i = 0; i < ENTITIES; i++) {
            VirtualArmorStandEntity stand = manager.createArmorStand(ScopeId.RUNTIME, position(i, 0), ArmorStandState.DEFAULT);
            for (UUID v : viewers) {
                stand.addViewer(v);
            }
            stands.add(stand);
        }
        return System.nanoTime() - start;
    }

    private int renderedCount(UUID viewer) {
        int n = 0;
        for (VirtualArmorStandEntity stand : stands) {
            if (stand.isRenderedFor(viewer)) {
                n++;
            }
        }
        return n;
    }

    @Test
    void callingThreadCostStaysLinearAndBudgetsSettle() throws Exception {
        long spawnNanos = spawnAll();
        await(() -> viewers.stream().allMatch(v -> renderedCount(v) == VIEW_LIMIT));

        long[] tickNanos = new long[TICKS];
        for (int t = 1; t <= TICKS; t++) {
            long start = System.nanoTime();
            for (int i = 0; i < stands.size(); i++) {
                stands.get(i).setPosition(position(i, t));
            }
            tickNanos[t - 1] = System.nanoTime() - start;
            Thread.sleep(50);
        }
        await(() -> viewers.stream().allMatch(v -> renderedCount(v) == VIEW_LIMIT));
        Arrays.sort(tickNanos);
        double p50Us = tickNanos[TICKS / 2] / 1e3;
        double spawnMs = spawnNanos / 1e6;
        System.out.printf("[EntityBudget] %d entities x %d viewers: spawn calling-thread %.2f ms, move tick p50 %.1f us (%.0f ns/entity)%n",
                ENTITIES, VIEWERS, spawnMs, p50Us, tickNanos[TICKS / 2] / (double) ENTITIES);

        assertTrue(p50Us < 2_000, "move tick cost on the calling thread: " + p50Us + " us");
        assertTrue(spawnMs < 60, "spawn cost on the calling thread: " + spawnMs + " ms");
    }

    @Test
    void orbitingEntitiesDoNotChurnAtTheViewLimit() throws Exception {
        spawnAll();
        await(() -> viewers.stream().allMatch(v -> renderedCount(v) == VIEW_LIMIT));
        Thread.sleep(200);
        bridge.clearDeliveries();

        for (int t = 1; t <= TICKS; t++) {
            for (int i = 0; i < stands.size(); i++) {
                stands.get(i).setPosition(position(i, t));
            }
            Thread.sleep(50);
        }
        Thread.sleep(300);
        long spawns = 0;
        long moves = 0;
        for (UUID viewer : viewers) {
            for (FakePlatformBridge.PacketRecord p : bridge.flattenedPacketsFor(viewer)) {
                if (p.kind().equals("SPAWN_AS")) {
                    spawns++;
                } else if (p.kind().equals("REL_MOVE") || p.kind().equals("POS_SYNC")) {
                    moves++;
                }
            }
        }
        spawns /= VIEWERS;
        moves /= VIEWERS;
        double seconds = TICKS * 0.05;
        System.out.printf("[EntityBudget] orbit %d ticks: %.1f spawns/s, %.1f moves/s per viewer%n",
                TICKS, spawns / seconds, moves / seconds);

        // Entities pass close to scattered viewers, so the true nearest set legitimately changes: ranking
        // without a margin measures ~49/s per viewer, with the margin ~24/s. The gate catches a regression to
        // no-margin ranking; the exact margin is covered by RenderBudgetBehaviorTest's hysteresis test.
        assertTrue(spawns / seconds < 30.0,
                "spawn/remove churn per viewer (no-margin ranking is ~49/s): " + spawns / seconds + "/s");
        assertTrue(moves > VIEW_LIMIT * TICKS / 2, "rendered entities must keep moving: " + moves + " moves");
    }

    private static void await(BooleanSupplier condition) throws InterruptedException {
        long deadline = System.nanoTime() + 10_000_000_000L;
        while (!condition.getAsBoolean()) {
            if (System.nanoTime() > deadline) {
                fail("condition not met in time");
            }
            Thread.sleep(5);
        }
    }
}
