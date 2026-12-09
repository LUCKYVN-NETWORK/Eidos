package me.stella.eidos.platform.spatial;

import me.stella.eidos.execution.engine.ResilientExecutionEngine;
import me.stella.eidos.testsupport.FakePlatformBridge;
import me.stella.eidos.testsupport.FakeSyncDispatcher;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.BooleanSupplier;
import java.util.logging.Level;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

class PlayerMovementListenerTest {

    private static final long NO_TIMER = 60_000L;

    private final UUID world = UUID.randomUUID();
    private final UUID otherWorld = UUID.randomUUID();
    private FakeSyncDispatcher sync;
    private ResilientExecutionEngine engine;
    private FakePlatformBridge bridge;
    private PlayerSpatialIndex index;
    private volatile List<PlayerSnapshot> captured = List.of();
    private final List<Set<UUID>> reports = new CopyOnWriteArrayList<>();

    @BeforeEach
    void setUp() {
        Logger logger = Logger.getLogger("PlayerMovementListenerTest");
        logger.setLevel(Level.OFF);
        sync = new FakeSyncDispatcher();
        engine = new ResilientExecutionEngine(logger, sync, 2);
        bridge = new FakePlatformBridge();
        index = new PlayerSpatialIndex(bridge, engine, logger, NO_TIMER, () -> captured);
        index.setMovementListener(ids -> reports.add(new HashSet<>(ids)));
    }

    @AfterEach
    void tearDown() {
        index.shutdown();
        engine.close();
        sync.close();
    }

    private PlayerSnapshot at(UUID id, UUID w, double x, double z) {
        return new PlayerSnapshot(id, w, x, 64, z, bridge.createHandle(id));
    }

    private void refreshAndAwaitPublished(UUID probe, double expectedX) {
        long deadline = System.nanoTime() + 5_000_000_000L;
        while (System.nanoTime() < deadline) {
            index.refreshNow();
            PlayerSnapshot p = index.point(probe);
            if (p != null && p.x() == expectedX) {
                return;
            }
            sleep(5);
        }
        fail("refresh never published x=" + expectedX);
    }

    private static void sleep(long ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            fail("interrupted");
        }
    }

    private static void await(BooleanSupplier condition) {
        long deadline = System.nanoTime() + 5_000_000_000L;
        while (System.nanoTime() < deadline) {
            if (condition.getAsBoolean()) {
                return;
            }
            sleep(5);
        }
        fail("condition not met in time");
    }

    @Test
    void reportsOnlyPlayersWhoChangedChunkOrWorld() {
        UUID inChunk = UUID.randomUUID();
        UUID acrossChunk = UUID.randomUUID();
        UUID acrossWorld = UUID.randomUUID();
        UUID still = UUID.randomUUID();
        captured = List.of(at(inChunk, world, 1, 1), at(acrossChunk, world, 1, 1),
                at(acrossWorld, world, 1, 1), at(still, world, 1, 1));
        index.start();
        await(() -> index.size() == 4);
        assertTrue(reports.isEmpty(), "the first snapshot has nothing to compare with");

        captured = List.of(at(inChunk, world, 15.9, 0.1), at(acrossChunk, world, 16.1, 1),
                at(acrossWorld, otherWorld, 1, 1), at(still, world, 1, 1));
        refreshAndAwaitPublished(acrossChunk, 16.1);
        await(() -> !reports.isEmpty());
        sleep(100);

        assertEquals(1, reports.size());
        assertEquals(Set.of(acrossChunk, acrossWorld), reports.get(0));
    }

    @Test
    void movesWithinAChunkAreNotReported() {
        UUID walker = UUID.randomUUID();
        captured = List.of(at(walker, world, 1, 1));
        index.start();
        await(() -> index.size() == 1);

        captured = List.of(at(walker, world, 14, 9));
        refreshAndAwaitPublished(walker, 14);
        sleep(150);
        assertTrue(reports.isEmpty(), "reported " + reports);
    }

    @Test
    void negativeChunkBoundaryCountsAsAChange() {
        UUID walker = UUID.randomUUID();
        captured = List.of(at(walker, world, 0.5, 0.5));
        index.start();
        await(() -> index.size() == 1);

        captured = List.of(at(walker, world, -0.5, 0.5));
        refreshAndAwaitPublished(walker, -0.5);
        await(() -> !reports.isEmpty());
        assertEquals(Set.of(walker), reports.get(0));
    }

    @Test
    void joinedAndLeftPlayersAreNotReported() {
        UUID stays = UUID.randomUUID();
        UUID leaves = UUID.randomUUID();
        UUID joins = UUID.randomUUID();
        captured = List.of(at(stays, world, 1, 1), at(leaves, world, 1, 1));
        index.start();
        await(() -> index.size() == 2);

        captured = new ArrayList<>(List.of(at(stays, world, 2, 2), at(joins, world, 500, 500)));
        refreshAndAwaitPublished(stays, 2);
        sleep(150);
        assertTrue(reports.isEmpty(), "reported " + reports);
    }
}
