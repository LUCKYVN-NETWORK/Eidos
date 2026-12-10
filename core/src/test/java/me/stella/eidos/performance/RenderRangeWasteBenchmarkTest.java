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
import java.util.TreeMap;
import java.util.UUID;
import java.util.function.BooleanSupplier;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

/**
 * Gates that a viewer far from every entity receives nothing while near viewers are unaffected, and that a
 * viewer teleporting along still entities is re-ranked; prints the measured packet rates and ranking cost.
 */
class RenderRangeWasteBenchmarkTest {

    private static final int ENTITIES = 200;
    private static final int NEAR_VIEWERS = 10;
    private static final int FAR_VIEWERS = 10;
    private static final int VIEW_LIMIT = 50;
    private static final int TICKS = 100;
    /** What the automatic range resolves to at the default view distance of 10 chunks. */
    private static final double RENDER_RANGE = 160.0;

    private FakeSyncDispatcher sync;
    private ResilientExecutionEngine engine;
    private FakePlatformBridge bridge;
    private PlayerSpatialIndex spatialIndex;
    private PacketFrameCoordinator frameCoordinator;
    private VirtualEntityManager manager;
    private final UUID world = UUID.randomUUID();
    private final Map<UUID, PlayerSnapshot> points = new HashMap<>();
    private final List<VirtualArmorStandEntity> stands = new ArrayList<>();

    @BeforeEach
    void setUp() {
        Logger log = Logger.getLogger("RenderRangeWasteBenchmarkTest");
        sync = new FakeSyncDispatcher();
        engine = new ResilientExecutionEngine(log, sync, 8);
        bridge = new FakePlatformBridge();
        spatialIndex = new PlayerSpatialIndex(bridge, engine, log);
        frameCoordinator = new PacketFrameCoordinator(bridge, engine, spatialIndex, log);
        manager = new VirtualEntityManager(bridge, engine, spatialIndex, frameCoordinator, new ClientProtocolGate(),
                VIEW_LIMIT, RENDER_RANGE, ExecutionMode.VIRTUAL);
    }

    @AfterEach
    void tearDown() {
        manager.despawnAll();
        frameCoordinator.clearAllPipelines();
        spatialIndex.shutdown();
        engine.close();
        sync.close();
    }

    private UUID viewerAt(double x, double z) {
        UUID v = UUID.randomUUID();
        points.put(v, new PlayerSnapshot(v, world, x, 64, z, bridge.createHandle(v)));
        return v;
    }

    private void moveViewer(UUID v, double x, double z) {
        PlayerSnapshot old = points.get(v);
        points.put(v, new PlayerSnapshot(v, world, x, 64, z, old.connectionHandle()));
        spatialIndex.setSnapshot(new HashMap<>(points));
    }

    private EntityPosition ring(int i, int tick, double cx) {
        double radius = 4 + (i % 9);
        double angle = (i * 0.37) + tick * 0.05;
        return EntityPosition.of(world, cx + Math.cos(angle) * radius, 64 + (i % 5) * 0.5, Math.sin(angle) * radius);
    }

    private int rendered(UUID viewer) {
        int n = 0;
        for (VirtualArmorStandEntity s : stands) {
            if (s.isRenderedFor(viewer)) {
                n++;
            }
        }
        return n;
    }

    private Map<String, Integer> kinds(UUID viewer) {
        Map<String, Integer> out = new TreeMap<>();
        for (FakePlatformBridge.PacketRecord p : bridge.flattenedPacketsFor(viewer)) {
            out.merge(p.kind(), 1, Integer::sum);
        }
        return out;
    }

    private int bytes(UUID viewer) {
        int total = 0;
        for (FakePlatformBridge.SentDelivery d : bridge.deliveries()) {
            if (d.playerId().equals(viewer)) {
                total += bridge.estimatePacketBytes(d.packet());
            }
        }
        return total;
    }

    @Test
    void farViewersReceiveNothing() throws Exception {
        List<UUID> near = new ArrayList<>();
        List<UUID> far = new ArrayList<>();
        for (int i = 0; i < NEAR_VIEWERS; i++) {
            near.add(viewerAt(i - 5, i - 5));
        }
        for (int i = 0; i < FAR_VIEWERS; i++) {
            far.add(viewerAt(300 + i, i));
        }
        spatialIndex.setSnapshot(new HashMap<>(points));
        for (int i = 0; i < ENTITIES; i++) {
            VirtualArmorStandEntity s = manager.createArmorStand(ScopeId.RUNTIME, ring(i, 0, 0), ArmorStandState.DEFAULT);
            for (UUID v : points.keySet()) {
                s.addViewer(v);
            }
            stands.add(s);
        }
        await(() -> near.stream().allMatch(v -> rendered(v) == VIEW_LIMIT));
        Thread.sleep(300);
        bridge.clearDeliveries();

        for (int t = 1; t <= TICKS; t++) {
            for (int i = 0; i < ENTITIES; i++) {
                stands.get(i).setPosition(ring(i, t, 0));
            }
            Thread.sleep(50);
        }
        Thread.sleep(300);
        double seconds = TICKS * 0.05;
        UUID f = far.get(0);
        UUID n = near.get(0);
        System.out.printf("[RenderRange] far viewer (300 blocks): rendered=%d, %.0f packets/s, %.0f bytes/s(est 64B/pkt), kinds=%s%n",
                rendered(f), bridge.flattenedPacketsFor(f).size() / seconds, bytes(f) / seconds, kinds(f));
        System.out.printf("[RenderRange] near viewer: rendered=%d, %.0f packets/s, %.0f bytes/s, kinds=%s%n",
                rendered(n), bridge.flattenedPacketsFor(n).size() / seconds, bytes(n) / seconds, kinds(n));
        long farTotal = far.stream().mapToLong(v -> bridge.flattenedPacketsFor(v).size()).sum();
        System.out.printf("[RenderRange] all %d far viewers: %.0f packets/s total (%.0f%% of all output)%n",
                FAR_VIEWERS, farTotal / seconds,
                100.0 * farTotal / Math.max(1, farTotal + near.stream().mapToLong(v -> bridge.flattenedPacketsFor(v).size()).sum()));

        for (UUID v : far) {
            assertEquals(0, rendered(v), "a viewer 300 blocks away renders nothing");
            assertEquals(0, bridge.flattenedPacketsFor(v).size(), "a viewer 300 blocks away receives no packets");
        }
        for (UUID v : near) {
            assertEquals(VIEW_LIMIT, rendered(v), "near viewers keep their full view");
            assertTrue(bridge.flattenedPacketsFor(v).size() / seconds > 300,
                    "near viewers keep receiving moves: " + kinds(v));
        }

        // CPU of ranking: direct recalculation (no packet changes expected, so this is the sort/scan cost).
        for (int rep = 0; rep < 200; rep++) {
            for (UUID v : points.keySet()) {
                manager.recalculateRenderBudget(v);
            }
        }
        int reps = 2000;
        long start = System.nanoTime();
        for (int rep = 0; rep < reps; rep++) {
            for (UUID v : points.keySet()) {
                manager.recalculateRenderBudget(v);
            }
        }
        long ns = System.nanoTime() - start;
        System.out.printf("[RenderRange] rank cost: %.1f us per viewer (%d entities); 20 viewers per drain = %.0f us; %d drains/s max => %.1f%% of one core at 20 drains/s%n",
                ns / 1e3 / reps / points.size(), ENTITIES, ns / 1e3 / reps, 20, (ns / 1e9 / reps) * 20 * 100);
    }

    @Test
    void teleportingViewerIsReRankedAlongStillEntities() throws Exception {
        // 200 still entities in a line, 2 blocks apart: x = 0..398.
        UUID v = viewerAt(0, 0);
        spatialIndex.setSnapshot(new HashMap<>(points));
        for (int i = 0; i < ENTITIES; i++) {
            VirtualArmorStandEntity s = manager.createArmorStand(ScopeId.RUNTIME, EntityPosition.of(world, i * 2.0, 64, 0), ArmorStandState.DEFAULT);
            s.addViewer(v);
            stands.add(s);
        }
        await(() -> rendered(v) == VIEW_LIMIT);
        Thread.sleep(300);
        bridge.clearDeliveries();

        // Viewer teleports to x=398 (same world); entities do not move. The teleport handler seeds the
        // index with the destination and marks the viewer dirty.
        moveViewer(v, 398, 0);
        manager.markBudgetDirty(v);
        long start = System.nanoTime();
        await(() -> nearestRendered(v, ENTITIES - VIEW_LIMIT, ENTITIES) == VIEW_LIMIT);
        System.out.printf("[RenderRange] after teleport 0 -> 398 (entities still): nearest-50 rendered in %d ms, kinds=%s%n",
                (System.nanoTime() - start) / 1_000_000L, kinds(v));

        bridge.clearDeliveries();
        moveViewer(v, 0, 0);
        manager.markBudgetDirty(v);
        await(() -> nearestRendered(v, 0, VIEW_LIMIT) == VIEW_LIMIT);
        Thread.sleep(300);
        System.out.printf("[RenderRange] after teleport back: nearest-50 rendered, kinds=%s%n", kinds(v));
    }

    private int nearestRendered(UUID viewer, int from, int toExclusive) {
        int n = 0;
        for (int i = from; i < toExclusive; i++) {
            if (stands.get(i).isRenderedFor(viewer)) {
                n++;
            }
        }
        return n;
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
