package me.stella.eidos.performance;

import me.stella.eidos.api.ScopeId;
import me.stella.eidos.execution.contract.ExecutionMode;
import me.stella.eidos.execution.engine.ResilientExecutionEngine;
import me.stella.eidos.platform.bridge.ClientProtocolGate;
import me.stella.eidos.platform.network.PacketFrame;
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
import java.util.function.BooleanSupplier;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

/**
 * Outbound send count of unframed entity operations at 200 entities x 20 viewers with a view limit of 50:
 * removing every entity (by destroying it or by dropping each viewer), moving every entity once, and changing
 * every entity's metadata once. Counts are per viewer after the output settles.
 */
class OutboundBatchingBenchmarkTest {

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
    void setUp() throws Exception {
        Logger log = Logger.getLogger("OutboundBatchingBenchmarkTest");
        sync = new FakeSyncDispatcher();
        engine = new ResilientExecutionEngine(log, sync, 8);
        bridge = new FakePlatformBridge();
        spatialIndex = new PlayerSpatialIndex(bridge, engine, log);
        frameCoordinator = new PacketFrameCoordinator(bridge, engine, spatialIndex, log);
        manager = new VirtualEntityManager(bridge, engine, spatialIndex, frameCoordinator, new ClientProtocolGate(),
                VIEW_LIMIT, ExecutionMode.VIRTUAL);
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
            VirtualArmorStandEntity stand = manager.createArmorStand(ScopeId.RUNTIME, 
                    EntityPosition.of(world, Math.cos(angle) * radius, 64 + (i % 5) * 0.5, Math.sin(angle) * radius),
                    ArmorStandState.DEFAULT);
            for (UUID v : viewers) {
                stand.addViewer(v);
            }
            stands.add(stand);
        }
        await(() -> viewers.stream().allMatch(v -> renderedCount(v) == VIEW_LIMIT));
        settle();
        // A drain has just started, so the operation under test lands in the following one, as in steady state.
        manager.markBudgetDirty(viewers.get(0));
        Thread.sleep(10);
        bridge.clearDeliveries();
    }

    @AfterEach
    void tearDown() {
        manager.despawnAll();
        frameCoordinator.clearAllPipelines();
        spatialIndex.shutdown();
        engine.close();
        sync.close();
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

    /** Waits until no delivery has arrived for 300 ms. */
    private void settle() throws InterruptedException {
        int last = -1;
        long stableSince = System.nanoTime();
        long deadline = System.nanoTime() + 10_000_000_000L;
        while (System.nanoTime() < deadline) {
            int now = bridge.deliveries().size();
            if (now != last) {
                last = now;
                stableSince = System.nanoTime();
            } else if (System.nanoTime() - stableSince > 300_000_000L) {
                return;
            }
            Thread.sleep(10);
        }
        fail("output never settled");
    }

    private record Result(double removePackets, double idsPerRemove, double idsTotal, double sends, int maxSends,
                          double callingMs, long coalesceCalls, double movesOrMeta) {
    }

    private Result measure(String name, Runnable operation, String... otherKinds) throws InterruptedException {
        long coalesceBefore = bridge.coalesceCalls();
        long start = System.nanoTime();
        operation.run();
        double callingMs = (System.nanoTime() - start) / 1e6;
        settle();
        long removes = 0;
        long ids = 0;
        long sends = 0;
        int maxSends = 0;
        long other = 0;
        for (UUID v : viewers) {
            int s = bridge.packetsFor(v).size();
            sends += s;
            maxSends = Math.max(maxSends, s);
            for (FakePlatformBridge.PacketRecord p : bridge.flattenedPacketsFor(v)) {
                if (p.kind().equals("REMOVE")) {
                    removes++;
                    ids += ((int[]) p.detail()).length;
                } else {
                    for (String kind : otherKinds) {
                        if (p.kind().equals(kind)) {
                            other++;
                        }
                    }
                }
            }
        }
        Result r = new Result(removes / (double) VIEWERS, removes == 0 ? 0 : ids / (double) removes, ids / (double) VIEWERS,
                sends / (double) VIEWERS, maxSends, callingMs, bridge.coalesceCalls() - coalesceBefore,
                other / (double) VIEWERS);
        System.out.printf("[OutboundBatching] %s: per viewer remove packets %.1f, ids/remove %.1f, sends %.1f (max %d),"
                        + " other packets %.1f, calling thread %.2f ms, coalesce calls %d%n",
                name, r.removePackets, r.idsPerRemove, r.sends, r.maxSends, r.movesOrMeta, r.callingMs, r.coalesceCalls);
        return r;
    }

    @Test
    void destroyLoop() throws Exception {
        Result r = measure("destroy loop", () -> stands.forEach(VirtualArmorStandEntity::destroy));
        assertEquals(VIEW_LIMIT, r.idsTotal, 0.0, "every rendered entity is removed exactly once");
        assertTrue(r.removePackets <= 2.0 && r.maxSends <= 2,
                "removes batch per drain, not per entity: " + r.removePackets + " packets, max " + r.maxSends + " sends");
    }

    @Test
    void removeViewerLoop() throws Exception {
        Result r = measure("removeViewer loop", () -> {
            for (VirtualArmorStandEntity stand : stands) {
                for (UUID v : viewers) {
                    stand.removeViewer(v);
                }
            }
        });
        assertTrue(r.idsTotal >= VIEW_LIMIT, "every rendered entity is removed: " + r.idsTotal);
        assertTrue(r.removePackets <= 2.0 && r.maxSends <= 2,
                "removes batch per drain, not per entity: " + r.removePackets + " packets, max " + r.maxSends + " sends");
    }

    @Test
    void framedDestroyLoop() throws Exception {
        Result r = measure("framed destroy loop", () -> {
            try (PacketFrame frame = frameCoordinator.openFrame()) {
                stands.forEach(VirtualArmorStandEntity::destroy);
            }
        });
        assertEquals(1.0, r.removePackets, 0.0, "adjacent removes in one frame merge into one packet per viewer");
        assertEquals(VIEW_LIMIT, r.idsPerRemove, 0.0, "the merged packet names every rendered entity");
        assertEquals(1, r.maxSends, "one send per viewer per frame");
        assertTrue(r.coalesceCalls <= VIEWERS, "at most one coalesce per distinct viewer list: " + r.coalesceCalls);
    }

    @Test
    void orbitBudgetChurn() throws Exception {
        int rounds = 12;
        long removes = 0;
        long ids = 0;
        for (int round = 1; round <= rounds; round++) {
            Map<UUID, PlayerSnapshot> moved = new HashMap<>();
            int index = 0;
            for (UUID v : viewers) {
                double angle = round * 0.5 + index++ * 0.31;
                moved.put(v, new PlayerSnapshot(v, world, Math.cos(angle) * 9, 64, Math.sin(angle) * 9,
                        bridge.createHandle(v)));
            }
            spatialIndex.setSnapshot(moved);
            for (UUID v : viewers) {
                manager.markBudgetDirty(v);
            }
            settle();
        }
        for (UUID v : viewers) {
            for (FakePlatformBridge.PacketRecord p : bridge.flattenedPacketsFor(v)) {
                if (p.kind().equals("REMOVE")) {
                    removes++;
                    ids += ((int[]) p.detail()).length;
                }
            }
        }
        System.out.printf("[OutboundBatching] orbit churn: %d rounds, remove packets per viewer per drain %.2f,"
                        + " ids per viewer per drain %.2f%n",
                rounds, removes / (double) (VIEWERS * rounds), ids / (double) (VIEWERS * rounds));
        assertTrue(ids > 0, "the orbit must churn the render budget");
        assertTrue(removes <= (long) VIEWERS * rounds,
                "budget churn despawns merge into at most one remove per viewer per drain: " + removes);
    }

    @Test
    void positionTick() throws Exception {
        Result r = measure("setPosition tick", () -> {
            for (VirtualArmorStandEntity stand : stands) {
                EntityPosition p = stand.position();
                stand.setPosition(EntityPosition.of(world, p.x() + 0.05, p.y(), p.z()));
            }
        }, "REL_MOVE", "POS_SYNC");
        assertTrue(r.movesOrMeta >= VIEW_LIMIT * 0.9, "rendered entities move: " + r.movesOrMeta);
        assertTrue(r.maxSends <= 2, "one send per viewer per drain: max " + r.maxSends);
    }

    @Test
    void metadataTick() throws Exception {
        ArmorStandState changed = ArmorStandState.builder().small(true).build();
        Result r = measure("metadata tick", () -> stands.forEach(s -> s.setState(changed)), "META_AS");
        assertEquals(VIEW_LIMIT, r.movesOrMeta, 0.0, "every rendered entity updates once");
        assertTrue(r.maxSends <= 2, "one send per viewer per drain: max " + r.maxSends);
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
