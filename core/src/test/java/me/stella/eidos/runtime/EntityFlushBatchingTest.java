package me.stella.eidos.runtime;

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
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BooleanSupplier;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

/** Unframed position and metadata changes are flushed by the shared drain, one delivery per viewer. */
class EntityFlushBatchingTest {

    private static final long AWAIT_MILLIS = 5_000L;
    private static final ArmorStandState CHANGED = ArmorStandState.builder().small(true).build();

    private FakeSyncDispatcher sync;
    private ResilientExecutionEngine engine;
    private FakePlatformBridge bridge;
    private PlayerSpatialIndex spatialIndex;
    private PacketFrameCoordinator frames;
    private VirtualEntityManager manager;
    private final UUID world = UUID.randomUUID();
    private final Map<UUID, PlayerSnapshot> snapshot = new HashMap<>();
    private final List<UUID> viewers = new ArrayList<>();

    @BeforeEach
    void setUp() {
        Logger log = Logger.getLogger("EntityFlushBatchingTest");
        sync = new FakeSyncDispatcher();
        engine = new ResilientExecutionEngine(log, sync, 4);
        bridge = new FakePlatformBridge();
        spatialIndex = new PlayerSpatialIndex(bridge, engine, log);
        frames = new PacketFrameCoordinator(bridge, engine, spatialIndex, log);
        manager = new VirtualEntityManager(bridge, engine, spatialIndex, frames, new ClientProtocolGate(),
                1_000, ExecutionMode.VIRTUAL);
    }

    @AfterEach
    void tearDown() {
        manager.despawnAll();
        frames.clearAllPipelines();
        spatialIndex.shutdown();
        engine.close();
        sync.close();
    }

    private UUID addViewer() {
        UUID v = UUID.randomUUID();
        snapshot.put(v, new PlayerSnapshot(v, world, 0, 64, 0, bridge.createHandle(v)));
        spatialIndex.setSnapshot(new HashMap<>(snapshot));
        viewers.add(v);
        return v;
    }

    /** Entities rendered for every viewer, then a quiet drain interval, so the next change waits for a fresh drain. */
    private List<VirtualArmorStandEntity> crowd(int count) {
        List<VirtualArmorStandEntity> crowd = new ArrayList<>();
        for (int i = 0; i < count; i++) {
            VirtualArmorStandEntity e = manager.createArmorStand(ScopeId.RUNTIME, EntityPosition.of(world, 1 + i * 0.1, 64, 0), ArmorStandState.DEFAULT);
            viewers.forEach(e::addViewer);
            crowd.add(e);
        }
        await("crowd rendered", () -> crowd.stream().allMatch(e -> viewers.stream().allMatch(e::isRenderedFor)));
        sleep(80);
        manager.markBudgetDirty(viewers.get(0));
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

    private static void await(String what, BooleanSupplier condition) {
        long deadline = System.nanoTime() + AWAIT_MILLIS * 1_000_000L;
        while (System.nanoTime() < deadline) {
            if (condition.getAsBoolean()) {
                return;
            }
            sleep(2);
        }
        fail("timed out waiting for: " + what);
    }

    private long moves(UUID viewer) {
        return count(viewer, "REL_MOVE") + count(viewer, "POS_SYNC");
    }

    private long count(UUID viewer, String kind) {
        return bridge.flattenedPacketsFor(viewer).stream().filter(r -> r.kind().equals(kind)).count();
    }

    @Test
    void changesToManyEntitiesLeaveAsOneDeliveryPerViewer() {
        UUID a = addViewer();
        UUID b = addViewer();
        UUID c = addViewer();
        List<VirtualArmorStandEntity> crowd = crowd(10);

        for (VirtualArmorStandEntity e : crowd) {
            EntityPosition p = e.position();
            e.setPosition(EntityPosition.of(world, p.x() + 0.5, p.y(), p.z()));
            e.setState(CHANGED);
        }

        await("every viewer received the moves", () -> viewers.stream().allMatch(v -> moves(v) == 10));
        sleep(150);
        for (UUID v : viewers) {
            assertEquals(10, moves(v));
            assertEquals(10, count(v, "META_AS"));
            assertEquals(1, bridge.packetsFor(v).size(), "one send for all ten entities");
        }
    }

    @Test
    void identicalViewersShareOneCoalescePerDistinctSequence() {
        for (int i = 0; i < 6; i++) {
            addViewer();
        }
        List<VirtualArmorStandEntity> crowd = crowd(10);
        long before = bridge.coalesceCalls();

        for (VirtualArmorStandEntity e : crowd) {
            EntityPosition p = e.position();
            e.setPosition(EntityPosition.of(world, p.x() + 0.5, p.y(), p.z()));
        }

        await("every viewer received the moves", () -> viewers.stream().allMatch(v -> moves(v) == 10));
        sleep(100);
        assertEquals(1, bridge.coalesceCalls() - before, "one coalesce for six identical viewers");
    }

    @Test
    void unchangedStateEmitsNothing() {
        UUID v = addViewer();
        List<VirtualArmorStandEntity> crowd = crowd(5);

        for (VirtualArmorStandEntity e : crowd) {
            e.setPosition(e.position());
            e.setState(ArmorStandState.DEFAULT);
            // Changed and changed back before the drain: the viewer's client already shows this state.
            e.setState(CHANGED);
            e.setState(ArmorStandState.DEFAULT);
        }

        sleep(250);
        assertEquals(0, bridge.packetsFor(v).size());
    }

    @Test
    void movementBelowTheEncodingResolutionEmitsNothingButATurnStillSends() {
        UUID v = addViewer();
        List<VirtualArmorStandEntity> crowd = crowd(5);

        // the first move of an entity is a full sync; settle it so the next ones are relative
        for (VirtualArmorStandEntity e : crowd) {
            EntityPosition p = e.position();
            e.setPosition(EntityPosition.of(world, p.x() + 0.5, p.y(), p.z()));
        }
        await("first moves delivered", () -> moves(v) == 5);
        sleep(100);
        bridge.clearDeliveries();

        for (VirtualArmorStandEntity e : crowd) {
            EntityPosition p = e.position();
            e.setPosition(EntityPosition.of(world, p.x() + 0.00002, p.y(), p.z()));
        }
        sleep(250);
        assertEquals(0, bridge.packetsFor(v).size(), "jitter below 1/4096 block sends no packet");

        for (VirtualArmorStandEntity e : crowd) {
            EntityPosition p = e.position();
            e.setPosition(new EntityPosition(world, p.x(), p.y(), p.z(), 90.0f, 0.0f));
        }
        await("turns delivered", () -> moves(v) == 5);
    }

    @Test
    void framedChangesStillFlushIntoTheCallersFrame() {
        UUID v = addViewer();
        List<VirtualArmorStandEntity> crowd = crowd(4);

        try (PacketFrame frame = frames.openFrame()) {
            for (VirtualArmorStandEntity e : crowd) {
                EntityPosition p = e.position();
                e.setPosition(EntityPosition.of(world, p.x() + 0.5, p.y(), p.z()));
            }
        }

        await("frame delivered", () -> moves(v) == 4);
        sleep(150);
        assertEquals(4, moves(v), "the drain adds nothing for entities the frame already flushed");
        assertEquals(1, bridge.packetsFor(v).size());
    }

    @Test
    void entityMovedWhileSpawningForANewViewerEndsAtTheServerPosition() {
        UUID early = addViewer();
        VirtualArmorStandEntity e = manager.createArmorStand(ScopeId.RUNTIME, EntityPosition.of(world, 2, 64, 0), ArmorStandState.DEFAULT);
        e.addViewer(early);
        await("rendered for the first viewer", () -> e.isRenderedFor(early));

        AtomicBoolean stop = new AtomicBoolean();
        Thread mover = new Thread(() -> {
            long i = 0;
            while (!stop.get()) {
                e.setPosition(EntityPosition.of(world, 2 + (i++ % 400) * 0.01, 64, 0));
                sleep(1);
            }
        }, "mover");
        mover.start();
        UUID late = addViewer();
        e.addViewer(late);
        await("rendered for the late viewer", () -> e.isRenderedFor(late));
        sleep(200);
        stop.set(true);
        try {
            mover.join(2_000);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
        }
        sleep(250);

        EntityPosition server = e.position();
        for (UUID v : List.of(early, late)) {
            double[] client = replay(v);
            assertTrue(Math.abs(client[0] - server.x()) < 0.01, "client x " + client[0] + " vs server " + server.x() + " for " + (v == late ? "late" : "early") + " viewer");
        }
    }

    /** Position of the entity on a viewer's client: the last spawn, then relative moves and position syncs. */
    private double[] replay(UUID viewer) {
        double x = Double.NaN;
        for (FakePlatformBridge.PacketRecord r : bridge.flattenedPacketsFor(viewer)) {
            switch (r.kind()) {
                case "SPAWN_AS" -> x = ((EntityPosition) r.detail()).x();
                case "POS_SYNC" -> x = Double.parseDouble(((String) r.detail()).split(",")[0]);
                case "REL_MOVE" -> x += Short.parseShort(((String) r.detail()).split(",")[0]) / 4096.0;
                default -> {
                }
            }
        }
        return new double[]{x};
    }
}
