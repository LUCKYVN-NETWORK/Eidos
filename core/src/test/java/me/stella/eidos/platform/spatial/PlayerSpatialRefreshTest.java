package me.stella.eidos.platform.spatial;

import me.stella.eidos.execution.contract.ExecutionMode;
import me.stella.eidos.execution.engine.ResilientExecutionEngine;
import me.stella.eidos.testsupport.FakePlatformBridge;
import me.stella.eidos.testsupport.FakeSyncDispatcher;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.AbstractList;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;
import java.util.logging.Level;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PlayerSpatialRefreshTest {

    private static final long NO_TIMER = 60_000L;

    private final UUID world = UUID.randomUUID();
    private FakeSyncDispatcher sync;
    private ResilientExecutionEngine engine;
    private FakePlatformBridge bridge;
    private Logger logger;
    private PlayerSpatialIndex index;

    @BeforeEach
    void setUp() {
        sync = new FakeSyncDispatcher();
        logger = Logger.getLogger("PlayerSpatialRefreshTest");
        logger.setLevel(Level.OFF);
        engine = new ResilientExecutionEngine(logger, sync, 2);
        bridge = new FakePlatformBridge();
    }

    @AfterEach
    void tearDown() {
        if (index != null) {
            index.shutdown();
        }
        engine.close();
        sync.close();
    }

    @Test
    void captureRunsOnTheMainThreadAndPublishesWhileTheMainThreadIsBusy() throws Exception {
        List<PlayerSnapshot> players = players(50);
        AtomicReference<String> captureThread = new AtomicReference<>();
        CountDownLatch captured = new CountDownLatch(1);
        CountDownLatch releaseMain = new CountDownLatch(1);
        index = index(() -> {
            captureThread.set(Thread.currentThread().getName());
            // Queue a main-thread blocker that runs right after this capture task: the build and publish
            // must not need the main thread. Queued from another thread, since SYNC work issued on the
            // main thread runs inline.
            Thread enqueue = new Thread(() -> engine.execute(ExecutionMode.SYNC, () -> awaitQuietly(releaseMain)));
            enqueue.start();
            joinQuietly(enqueue);
            captured.countDown();
            return players;
        });

        index.start();
        try {
            assertTrue(captured.await(2, TimeUnit.SECONDS));
            awaitSize(50);
        } finally {
            releaseMain.countDown();
        }
        assertEquals("FakeServerMain", captureThread.get());
    }

    @Test
    void playerRemovedBetweenCaptureAndPublishStaysRemoved() throws Exception {
        List<PlayerSnapshot> players = players(10);
        UUID quitter = players.getFirst().playerId();
        GatedList gated = new GatedList(players);
        index = index(() -> gated);

        index.start();
        assertTrue(gated.building.await(2, TimeUnit.SECONDS), "build never started");
        index.removePlayer(quitter);
        gated.release.countDown();

        awaitSize(9);
        assertNull(index.point(quitter), "stale refresh resurrected a player who quit");
    }

    @Test
    void replacementBetweenCaptureAndPublishWins() throws Exception {
        GatedList gated = new GatedList(players(10));
        index = index(() -> gated);
        List<PlayerSnapshot> replacement = players(3);

        index.start();
        assertTrue(gated.building.await(2, TimeUnit.SECONDS));
        index.setSnapshot(Map.of(
                replacement.get(0).playerId(), replacement.get(0),
                replacement.get(1).playerId(), replacement.get(1),
                replacement.get(2).playerId(), replacement.get(2)));
        gated.release.countDown();

        Thread.sleep(100);
        assertEquals(3, index.size());
    }

    @Test
    void failedCaptureClearsTheInFlightGuard() throws Exception {
        AtomicInteger calls = new AtomicInteger();
        List<PlayerSnapshot> players = players(4);
        index = index(() -> {
            if (calls.getAndIncrement() == 0) {
                throw new IllegalStateException("first capture fails");
            }
            return players;
        });

        index.start();
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(2);
        while (index.size() != 4 && System.nanoTime() < deadline) {
            index.refreshNow();
            Thread.sleep(10);
        }
        assertEquals(4, index.size());
        assertTrue(calls.get() >= 2);
    }

    @Test
    void refreshFailsQuietlyWhenTheMainThreadIsUnavailable() throws Exception {
        sync.setAvailable(false);
        index = index(() -> players(1));

        index.start();
        Thread.sleep(50);
        sync.setAvailable(true);
        index.refreshNow();

        awaitSize(1);
        assertNotNull(index.snapshot());
    }

    /** A refresh refused because the runtime is shutting down is expected and must not log a warning. */
    @Test
    void refreshRefusedDuringShutdownLogsNothing() throws Exception {
        List<java.util.logging.LogRecord> warnings = new java.util.concurrent.CopyOnWriteArrayList<>();
        java.util.logging.Handler capture = new java.util.logging.Handler() {
            @Override
            public void publish(java.util.logging.LogRecord record) {
                if (record.getLevel().intValue() >= Level.WARNING.intValue()) {
                    warnings.add(record);
                }
            }

            @Override
            public void flush() {
            }

            @Override
            public void close() {
            }
        };
        logger.setLevel(Level.ALL);
        logger.setUseParentHandlers(false);
        logger.addHandler(capture);
        try {
            index = index(() -> players(1));
            index.start();
            awaitSize(1);

            engine.markShuttingDown();
            index.refreshNow();
            Thread.sleep(100);

            assertTrue(warnings.isEmpty(), "warnings logged during shutdown: " + warnings.stream()
                    .map(java.util.logging.LogRecord::getMessage).toList());
        } finally {
            logger.removeHandler(capture);
            logger.setUseParentHandlers(true);
            logger.setLevel(Level.OFF);
        }
    }

    private PlayerSpatialIndex index(Supplier<List<PlayerSnapshot>> capture) {
        return new PlayerSpatialIndex(bridge, engine, logger, NO_TIMER, capture);
    }

    private List<PlayerSnapshot> players(int count) {
        List<PlayerSnapshot> out = new ArrayList<>(count);
        for (int i = 0; i < count; i++) {
            UUID id = UUID.randomUUID();
            out.add(new PlayerSnapshot(id, world, i * 7.0, 64.0, -i * 5.0, bridge.createHandle(id)));
        }
        return out;
    }

    private void awaitSize(int expected) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(2);
        while (index.size() != expected && System.nanoTime() < deadline) {
            Thread.sleep(2);
        }
        assertEquals(expected, index.size());
    }

    private static void awaitQuietly(CountDownLatch latch) {
        try {
            latch.await(5, TimeUnit.SECONDS);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
        }
    }

    private static void joinQuietly(Thread thread) {
        try {
            thread.join(2_000);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
        }
    }

    /** Blocks the building thread on first iteration until released. */
    private static final class GatedList extends AbstractList<PlayerSnapshot> {
        final CountDownLatch building = new CountDownLatch(1);
        final CountDownLatch release = new CountDownLatch(1);
        private final List<PlayerSnapshot> delegate;

        GatedList(List<PlayerSnapshot> delegate) {
            this.delegate = delegate;
        }

        @Override
        public Iterator<PlayerSnapshot> iterator() {
            building.countDown();
            awaitQuietly(release);
            return delegate.iterator();
        }

        @Override
        public PlayerSnapshot get(int i) {
            return delegate.get(i);
        }

        @Override
        public int size() {
            return delegate.size();
        }
    }
}
