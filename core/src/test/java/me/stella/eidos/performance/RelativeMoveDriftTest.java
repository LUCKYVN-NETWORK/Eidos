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
import java.util.logging.Logger;

import me.stella.eidos.runtime.tracking.RelativeMoveTracker;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Replays every viewer's packet log into a client-side position model (spawn sets an absolute position, a
 * relative move adds its 1/4096 fixed-point delta, a position sync sets an absolute position) and compares it
 * with the server position once the system has settled. Entities orbit while viewers' render budgets churn,
 * so viewers are spawned mid-motion; framed and unframed updates overlap; one viewer is congested.
 */
class RelativeMoveDriftTest {

    private static final double TOLERANCE = 1.0 / 2048.0; // fixed-point resolution is 1/4096
    private static final int ENTITIES = 40;
    private static final int VIEWERS = 4;
    private static final int VIEW_LIMIT = 10;
    private static final long STEP_NANOS = 10_000_000L;

    private final Logger log = Logger.getLogger("RelativeMoveDriftTest");
    private final UUID world = UUID.randomUUID();
    private final List<UUID> viewers = new ArrayList<>();
    private final List<VirtualArmorStandEntity> entities = new ArrayList<>();

    private FakeSyncDispatcher sync;
    private ResilientExecutionEngine engine;
    private FakePlatformBridge bridge;
    private PlayerSpatialIndex spatialIndex;
    private PacketFrameCoordinator frames;
    private VirtualEntityManager manager;

    @BeforeEach
    void setUp() {
        sync = new FakeSyncDispatcher();
        engine = new ResilientExecutionEngine(log, sync, 8);
        bridge = new FakePlatformBridge();
        spatialIndex = new PlayerSpatialIndex(bridge, engine, log);
        frames = new PacketFrameCoordinator(bridge, engine, spatialIndex, log);
        manager = new VirtualEntityManager(bridge, engine, spatialIndex, frames, new ClientProtocolGate(),
                VIEW_LIMIT, ExecutionMode.VIRTUAL);
        double[][] spots = {{10, 0}, {-10, 0}, {0, 10}, {0, -10}};
        Map<UUID, PlayerSnapshot> snapshot = new HashMap<>();
        for (int i = 0; i < VIEWERS; i++) {
            UUID v = UUID.randomUUID();
            viewers.add(v);
            snapshot.put(v, new PlayerSnapshot(v, world, spots[i][0], 64, spots[i][1], bridge.createHandle(v)));
        }
        spatialIndex.setSnapshot(snapshot);
        for (int i = 0; i < ENTITIES; i++) {
            VirtualArmorStandEntity e = manager.createArmorStand(ScopeId.RUNTIME, orbit(i, 0), ArmorStandState.DEFAULT);
            entities.add(e);
            for (UUID v : viewers) {
                e.addViewer(v);
            }
        }
    }

    @AfterEach
    void tearDown() {
        manager.despawnAll();
        frames.clearAllPipelines();
        spatialIndex.shutdown();
        engine.close();
        sync.close();
    }

    private EntityPosition orbit(int index, long tick) {
        double radius = 8 + (index % 10) * 1.5;
        double speed = 0.02 + (index % 5) * 0.004;
        double angle = index * 0.7 + tick * speed;
        return EntityPosition.of(world, Math.cos(angle) * radius, 64, Math.sin(angle) * radius);
    }

    private void settle() throws InterruptedException {
        long deadline = System.nanoTime() + 30_000_000_000L;
        int last = -1;
        long stableSince = System.nanoTime();
        while (System.nanoTime() < deadline) {
            Thread.sleep(25);
            int now = bridge.deliveries().size();
            if (now != last) {
                last = now;
                stableSince = System.nanoTime();
            } else if (System.nanoTime() - stableSince > 400_000_000L) {
                return;
            }
        }
    }

    /** Replays a viewer's log; returns entity id to client position. */
    private Map<Integer, double[]> client(UUID viewer) {
        Map<Integer, double[]> pos = new HashMap<>();
        for (FakePlatformBridge.PacketRecord r : bridge.flattenedPacketsFor(viewer)) {
            switch (r.kind()) {
                case "SPAWN_AS" -> {
                    EntityPosition p = (EntityPosition) r.detail();
                    pos.put(r.entityId(), new double[]{p.x(), p.y(), p.z()});
                }
                case "REL_MOVE" -> {
                    double[] c = pos.get(r.entityId());
                    if (c != null) {
                        String[] d = ((String) r.detail()).split(",");
                        for (int k = 0; k < 3; k++) {
                            c[k] += Long.parseLong(d[k]) / 4096.0;
                        }
                    }
                }
                case "POS_SYNC" -> {
                    String[] d = ((String) r.detail()).split(",");
                    pos.put(r.entityId(), new double[]{Double.parseDouble(d[0]), Double.parseDouble(d[1]),
                            Double.parseDouble(d[2])});
                }
                case "REMOVE" -> {
                    for (int id : (int[]) r.detail()) {
                        pos.remove(id);
                    }
                }
                default -> {
                }
            }
        }
        return pos;
    }

    private record Drift(double max, double avg, int pairs, int drifted) {
        @Override
        public String toString() {
            return String.format("pairs=%d drifted=%d max=%.5f avg=%.5f", pairs, drifted, max, avg);
        }
    }

    private Drift measure() {
        double max = 0;
        double sum = 0;
        int pairs = 0;
        int drifted = 0;
        for (UUID v : viewers) {
            Map<Integer, double[]> client = client(v);
            for (VirtualArmorStandEntity e : entities) {
                if (!e.isRenderedFor(v)) {
                    continue;
                }
                double[] c = client.get(e.entityId());
                EntityPosition s = e.position();
                double err = c == null ? Double.POSITIVE_INFINITY
                        : Math.sqrt(Math.pow(c[0] - s.x(), 2) + Math.pow(c[1] - s.y(), 2) + Math.pow(c[2] - s.z(), 2));
                pairs++;
                max = Math.max(max, err);
                sum += err;
                if (err > TOLERANCE) {
                    drifted++;
                }
            }
        }
        return new Drift(max, pairs == 0 ? 0 : sum / pairs, pairs, drifted);
    }

    private long moveEvery(long millis, java.util.function.LongConsumer step) throws InterruptedException {
        long start = System.nanoTime();
        long end = start + millis * 1_000_000L;
        while (System.nanoTime() < end) {
            long tick = (System.nanoTime() - start) / STEP_NANOS;
            step.accept(tick);
            Thread.sleep(10);
        }
        return (System.nanoTime() - start) / STEP_NANOS + 1;
    }

    /** Moves the whole orbit on a few more ticks, counting how many it takes the client to agree again. */
    private int persistenceTicks(long fromTick) throws InterruptedException {
        for (int n = 1; n <= 20; n++) {
            long tick = fromTick + n * 3L;
            for (int i = 0; i < ENTITIES; i++) {
                entities.get(i).setPosition(orbit(i, tick));
            }
            settle();
            if (measure().drifted == 0) {
                return n;
            }
        }
        return 21;
    }

    @Test
    void orbitWithBudgetChurnKeepsClientsOnServerPosition() throws Exception {
        long last = moveEvery(4_000, tick -> {
            for (int i = 0; i < ENTITIES; i++) {
                entities.get(i).setPosition(orbit(i, tick));
            }
        });
        for (int i = 0; i < ENTITIES; i++) {
            entities.get(i).setPosition(orbit(i, last));
        }
        settle();
        Drift drift = measure();
        System.out.println("RelativeMoveDrift orbit: " + drift);
        int persisted = 0;
        if (drift.drifted > 0) {
            persisted = persistenceTicks(last);
            System.out.println("RelativeMoveDrift orbit: further moves until clean = " + persisted + " (21 = never)");
        }
        assertTrue(drift.pairs > 0, "no rendered pairs");
        assertTrue(drift.drifted == 0, "client drift " + drift);
    }

    @Test
    void framedAndUnframedUpdatesOfOneEntityDoNotDrift() throws Exception {
        long begin = System.nanoTime();
        long endAt = begin + 4_000_000_000L;
        Thread framed = new Thread(() -> {
            try {
                while (System.nanoTime() < endAt) {
                    long tick = (System.nanoTime() - begin) / STEP_NANOS;
                    try (PacketFrame f = frames.openFrame()) {
                        for (int i = 0; i < ENTITIES; i += 2) {
                            entities.get(i).setPositionFast(orbit(i, tick));
                        }
                    }
                    Thread.sleep(7);
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }, "drift-framed");
        framed.start();
        long last = moveEvery(4_000, tick -> {
            for (int i = 0; i < ENTITIES; i++) {
                entities.get(i).setPosition(orbit(i, tick));
            }
        });
        framed.join();
        for (int i = 0; i < ENTITIES; i++) {
            entities.get(i).setPosition(orbit(i, last));
        }
        settle();
        Drift drift = measure();
        System.out.println("RelativeMoveDrift framed+unframed: " + drift);
        assertTrue(drift.pairs > 0, "no rendered pairs");
        assertTrue(drift.drifted == 0, "client drift " + drift);
    }

    @Test
    void congestedViewerIsResyncedOnceItRecovers() throws Exception {
        UUID congested = viewers.get(0);
        bridge.setPendingOutboundBytes(congested, Long.MAX_VALUE / 2);
        long last = moveEvery(2_000, tick -> {
            for (int i = 0; i < ENTITIES; i++) {
                entities.get(i).setPosition(orbit(i, tick));
            }
        });
        for (int i = 0; i < ENTITIES; i++) {
            entities.get(i).setPosition(orbit(i, last));
        }
        Thread.sleep(300);
        bridge.setPendingOutboundBytes(congested, 0);
        settle();
        Drift drift = measure();
        System.out.println("RelativeMoveDrift congested: " + drift);
        assertTrue(drift.pairs > 0, "no rendered pairs");
        assertTrue(drift.drifted == 0, "client drift " + drift);
    }

    @Test
    void trackerComputesEachDeltaFromTheViewersOwnBase() {
        RelativeMoveTracker tracker = new RelativeMoveTracker();
        UUID early = UUID.randomUUID();
        UUID late = UUID.randomUUID();
        UUID peer = UUID.randomUUID();
        tracker.anchor(early, EntityPosition.of(world, 0, 64, 0));
        tracker.anchor(peer, EntityPosition.of(world, 0, 64, 0));
        tracker.anchor(late, EntityPosition.of(world, 1.5, 64, 0));

        tracker.begin(bridge, 7, EntityPosition.of(world, 1, 64, 0), true); // the first batch is always a sync
        RelativeMoveTracker.Batch batch = tracker.begin(bridge, 7, EntityPosition.of(world, 2, 64, 0), true);
        FakePlatformBridge.PacketRecord a = (FakePlatformBridge.PacketRecord) batch.packetFor(early);
        FakePlatformBridge.PacketRecord b = (FakePlatformBridge.PacketRecord) batch.packetFor(late);
        FakePlatformBridge.PacketRecord c = (FakePlatformBridge.PacketRecord) batch.packetFor(peer);
        assertEquals("REL_MOVE", a.kind());
        assertEquals("8192,0,0", a.detail());
        assertEquals("2048,0,0", b.detail());
        assertSame(a, c, "viewers that agree share one packet instance");
    }
}
