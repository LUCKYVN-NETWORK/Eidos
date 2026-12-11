package me.stella.eidos.platform.spatial;

import me.stella.eidos.api.ScopeId;
import me.stella.eidos.api.EidosConfig;
import me.stella.eidos.execution.contract.ExecutionMode;
import me.stella.eidos.execution.engine.ResilientExecutionEngine;
import me.stella.eidos.platform.bridge.ClientProtocolGate;
import me.stella.eidos.platform.network.PacketFrameCoordinator;
import me.stella.eidos.runtime.entity.VirtualArmorStandEntity;
import me.stella.eidos.runtime.model.ArmorStandState;
import me.stella.eidos.runtime.model.EntityPosition;
import me.stella.eidos.runtime.tracking.VirtualEntityManager;
import me.stella.eidos.testsupport.FakePlatformBridge;
import me.stella.eidos.testsupport.FakeSyncDispatcher;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.UUID;
import java.util.function.BooleanSupplier;
import java.util.logging.Level;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

/** Viewers and entities are ranked again after a 2 block horizontal move, not only after a chunk change. */
class RerankCadenceTest {

    private final UUID world = UUID.randomUUID();
    private FakeSyncDispatcher sync;
    private ResilientExecutionEngine engine;
    private FakePlatformBridge bridge;
    private PlayerSpatialIndex index;
    private PacketFrameCoordinator frames;
    private VirtualEntityManager manager;
    private volatile List<PlayerSnapshot> captured = List.of();

    @BeforeEach
    void setUp() {
        Logger logger = Logger.getLogger("RerankCadenceTest");
        logger.setLevel(Level.OFF);
        sync = new FakeSyncDispatcher();
        engine = new ResilientExecutionEngine(logger, sync, 4);
        bridge = new FakePlatformBridge();
        index = new PlayerSpatialIndex(bridge, engine, logger, 60_000L, () -> captured);
        frames = new PacketFrameCoordinator(bridge, engine, index, logger);
    }

    private void manager(int limit, double range) {
        manager = new VirtualEntityManager(bridge, engine, index, frames, new ClientProtocolGate(),
                limit, range, ExecutionMode.VIRTUAL);
        index.setSnapshotListener(manager::onSnapshotPublished);
    }

    @AfterEach
    void tearDown() {
        if (manager != null) {
            manager.despawnAll();
        }
        frames.clearAllPipelines();
        index.shutdown();
        engine.close();
        sync.close();
    }

    private static void sleep(long ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            fail("interrupted");
        }
    }

    private static void await(String what, BooleanSupplier condition) {
        long deadline = System.nanoTime() + 10_000_000_000L;
        while (System.nanoTime() < deadline) {
            if (condition.getAsBoolean()) {
                return;
            }
            sleep(5);
        }
        fail("timed out waiting for " + what);
    }

    private static void holds(String what, long millis, BooleanSupplier condition) {
        long deadline = System.nanoTime() + millis * 1_000_000L;
        while (System.nanoTime() < deadline) {
            if (!condition.getAsBoolean()) {
                fail("stopped holding: " + what);
            }
            sleep(5);
        }
    }

    private void viewerAt(UUID viewer, double x) {
        captured = List.of(new PlayerSnapshot(viewer, world, x, 64, 0, bridge.createHandle(viewer)));
    }

    private void refresh() {
        index.refreshNow();
        sleep(150);
    }

    @Test
    void defaultSnapshotPeriodIsOneHundredMillis() {
        assertEquals(100L, PlayerSpatialIndex.DEFAULT_REFRESH_MILLIS);
        assertEquals(100L, EidosConfig.defaults().spatialSnapshotPeriodMillis());
        assertEquals(100L, EidosConfig.fromYaml(new YamlConfiguration()).spatialSnapshotPeriodMillis());
    }

    @Test
    void aViewerIsRankedAgainOnceItMovedTwoBlocksInsideOneChunk() {
        manager(1, 0.0d);
        UUID viewer = UUID.randomUUID();
        viewerAt(viewer, 8.0);
        index.start();
        await("viewer indexed", () -> index.point(viewer) != null);

        // Incumbent A is 10 blocks away; B is 11.4 away, and would win once the viewer is 1.4 blocks nearer.
        VirtualArmorStandEntity a = manager.createArmorStand(ScopeId.RUNTIME, EntityPosition.of(world, 18, 64, 0), ArmorStandState.DEFAULT);
        VirtualArmorStandEntity b = manager.createArmorStand(ScopeId.RUNTIME, EntityPosition.of(world, -3.4, 64, 0), ArmorStandState.DEFAULT);
        a.addViewer(viewer);
        b.addViewer(viewer);
        await("nearest entity rendered", () -> a.isRenderedFor(viewer));
        assertTrue(!b.isRenderedFor(viewer));

        viewerAt(viewer, 6.6); // 1.4 blocks, same chunk: no new ranking
        refresh();
        holds("incumbent kept below the 2 block threshold", 300, () -> a.isRenderedFor(viewer) && !b.isRenderedFor(viewer));

        viewerAt(viewer, 5.5); // 2.5 blocks from where it was ranked, still chunk 0
        refresh();
        await("ranked again after 2 blocks", () -> b.isRenderedFor(viewer) && !a.isRenderedFor(viewer));
    }

    @Test
    void slowWalkingAccumulatesAgainstTheLastRankingNotTheLastSnapshot() {
        manager(1, 0.0d);
        UUID viewer = UUID.randomUUID();
        viewerAt(viewer, 8.0);
        index.start();
        await("viewer indexed", () -> index.point(viewer) != null);
        VirtualArmorStandEntity a = manager.createArmorStand(ScopeId.RUNTIME, EntityPosition.of(world, 18, 64, 0), ArmorStandState.DEFAULT);
        VirtualArmorStandEntity b = manager.createArmorStand(ScopeId.RUNTIME, EntityPosition.of(world, -3.4, 64, 0), ArmorStandState.DEFAULT);
        a.addViewer(viewer);
        b.addViewer(viewer);
        await("nearest entity rendered", () -> a.isRenderedFor(viewer));

        // 0.5 blocks per refresh never moves 2 blocks between two snapshots.
        for (double x = 7.5; x >= 5.4; x -= 0.5) {
            viewerAt(viewer, x);
            refresh();
        }
        await("ranked again once the walk added up to 2 blocks", () -> b.isRenderedFor(viewer));
    }

    @Test
    void quitLeavesNoRankingPosition() {
        manager(50, 0.0d);
        UUID viewer = UUID.randomUUID();
        viewerAt(viewer, 8.0);
        index.start();
        await("viewer indexed", () -> index.point(viewer) != null);
        VirtualArmorStandEntity a = manager.createArmorStand(ScopeId.RUNTIME, EntityPosition.of(world, 18, 64, 0), ArmorStandState.DEFAULT);
        a.addViewer(viewer);
        await("rendered", () -> a.isRenderedFor(viewer));
        assertEquals(1, manager.rankedViewerCount());

        manager.handlePlayerQuit(viewer);
        assertEquals(0, manager.rankedViewerCount());
    }

    @Test
    void setPositionFastRanksOnlyAfterTwoBlocksFromTheLastRanking() {
        manager(50, 100.0d);
        UUID viewer = UUID.randomUUID();
        viewerAt(viewer, 0.0);
        index.start();
        await("viewer indexed", () -> index.point(viewer) != null);
        VirtualArmorStandEntity e = manager.createArmorStand(ScopeId.RUNTIME, EntityPosition.of(world, 99.4, 64, 0), ArmorStandState.DEFAULT);
        e.addViewer(viewer);
        await("rendered inside the range", () -> e.isRenderedFor(viewer));
        sleep(150);

        e.setPositionFast(EntityPosition.of(world, 100.9, 64, 0)); // 1.5 blocks: no ranking
        holds("not re-ranked after a 1.5 block fast move", 300, () -> e.isRenderedFor(viewer));

        e.setPositionFast(EntityPosition.of(world, 101.6, 64, 0)); // 2.2 blocks from the ranked spot
        await("re-ranked and removed beyond the range", () -> !e.isRenderedFor(viewer));
    }
}
