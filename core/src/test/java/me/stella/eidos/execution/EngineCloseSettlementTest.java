package me.stella.eidos.execution;

import me.stella.eidos.execution.contract.ExecutionMode;
import me.stella.eidos.execution.contract.TaskHandle;
import me.stella.eidos.execution.engine.ResilientExecutionEngine;
import me.stella.eidos.testsupport.FakeSyncDispatcher;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.logging.Level;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Every status the engine hands out completes once the engine closes; a status failed by close means the task
 * never ran.
 */
class EngineCloseSettlementTest {

    private FakeSyncDispatcher sync;
    private ResilientExecutionEngine engine;

    @BeforeEach
    void setUp() {
        Logger logger = Logger.getLogger("EngineCloseSettlementTest");
        logger.setLevel(Level.OFF);
        sync = new FakeSyncDispatcher();
        engine = new ResilientExecutionEngine(logger, sync, 2);
    }

    @AfterEach
    void tearDown() {
        engine.close();
        sync.close();
    }

    @Test
    void queuedAsyncSubmitsFailWithoutRunning() throws Exception {
        CountDownLatch blockers = new CountDownLatch(2);
        CountDownLatch release = new CountDownLatch(1);
        for (int i = 0; i < 2; i++) {
            engine.submit(ExecutionMode.ASYNC, () -> {
                blockers.countDown();
                awaitQuietly(release);
            });
        }
        assertTrue(blockers.await(2, TimeUnit.SECONDS));

        AtomicInteger ran = new AtomicInteger();
        List<CompletableFuture<Integer>> queued = new ArrayList<>();
        for (int i = 0; i < 100; i++) {
            queued.add(engine.supply(ExecutionMode.ASYNC, ran::incrementAndGet));
        }
        engine.close();
        release.countDown();

        for (CompletableFuture<Integer> status : queued) {
            assertClosedBeforeRun(status);
        }
        assertEquals(0, ran.get());
        assertEquals(0, engine.metrics().awaiting(), "abandoned tasks still counted as awaiting");
    }

    @Test
    void pendingDelayedTasksFailWithoutRunningOnEveryLane() throws Exception {
        AtomicInteger ran = new AtomicInteger();
        List<CompletableFuture<?>> pending = new ArrayList<>();
        for (ExecutionMode lane : List.of(ExecutionMode.ASYNC, ExecutionMode.VIRTUAL)) {
            pending.add(engine.schedule(lane, Duration.ofMinutes(5), ran::incrementAndGet).status());
            pending.add(engine.schedule(lane, Duration.ofMinutes(5), (Runnable) ran::incrementAndGet).status());
        }
        engine.close();

        for (CompletableFuture<?> status : pending) {
            assertClosedBeforeRun(status);
        }
        assertEquals(0, ran.get());
        assertEquals(0, engine.metrics().awaiting());
    }

    @Test
    void periodicStatusesCompleteAtClose() throws Exception {
        List<CompletableFuture<Void>> periodic = new ArrayList<>();
        for (ExecutionMode lane : List.of(ExecutionMode.ASYNC, ExecutionMode.VIRTUAL)) {
            periodic.add(engine.scheduleAtFixedRate(lane, Duration.ZERO, Duration.ofMillis(5), () -> { }).status());
            periodic.add(engine.scheduleWithFixedDelay(lane, Duration.ZERO, Duration.ofMillis(5), () -> { }).status());
        }
        Thread.sleep(30);
        engine.close();

        for (CompletableFuture<Void> status : periodic) {
            ExecutionException ex = assertThrowsWithin(status);
            assertInstanceOf(RejectedExecutionException.class, ex.getCause());
        }
        assertEquals(0, engine.metrics().looping());
    }

    @Test
    void cancelledTaskStaysCancelledAfterClose() {
        TaskHandle<Integer> handle = engine.schedule(ExecutionMode.ASYNC, Duration.ofMinutes(5), () -> 1);
        assertTrue(handle.cancel());
        engine.close();

        assertTrue(handle.status().isCancelled());
    }

    /**
     * Close races timers firing and dispatching. Each status must end either in success with its task run, or
     * failed with the task not run: never both, never neither.
     */
    @Test
    void closeRacingTimersIsExact() throws Exception {
        for (int round = 0; round < 10; round++) {
            Logger logger = Logger.getLogger("EngineCloseSettlementTest.race");
            logger.setLevel(Level.OFF);
            ResilientExecutionEngine racing = new ResilientExecutionEngine(logger, sync, 2);
            int tasks = 200;
            AtomicBoolean[] ran = new AtomicBoolean[tasks];
            List<CompletableFuture<Integer>> statuses = new ArrayList<>();
            for (int i = 0; i < tasks; i++) {
                AtomicBoolean flag = new AtomicBoolean();
                ran[i] = flag;
                ExecutionMode lane = i % 2 == 0 ? ExecutionMode.ASYNC : ExecutionMode.VIRTUAL;
                statuses.add(racing.schedule(lane, Duration.ofNanos(ThreadLocalRandom.current().nextLong(0, 2_000_000)), () -> {
                    flag.set(true);
                    return 1;
                }).status());
            }
            Thread.sleep(ThreadLocalRandom.current().nextInt(0, 3));
            racing.close();

            int succeeded = 0;
            int refused = 0;
            for (int i = 0; i < tasks; i++) {
                CompletableFuture<Integer> status = statuses.get(i);
                try {
                    assertEquals(1, status.get(5, TimeUnit.SECONDS));
                    assertTrue(ran[i].get(), "succeeded without running");
                    succeeded++;
                } catch (ExecutionException ex) {
                    if (ex.getCause() instanceof RejectedExecutionException) {
                        assertFalse(ran[i].get(), "reported closed-before-run but the task ran");
                        refused++;
                    } else {
                        // Interrupted mid-run by shutdownNow: the task started, which is also exact.
                        assertTrue(ran[i].get());
                        succeeded++;
                    }
                }
            }
            assertEquals(tasks, succeeded + refused);
        }
    }

    private static void assertClosedBeforeRun(CompletableFuture<?> status) throws Exception {
        ExecutionException ex = assertThrowsWithin(status);
        assertInstanceOf(RejectedExecutionException.class, ex.getCause());
    }

    private static ExecutionException assertThrowsWithin(CompletableFuture<?> status) throws Exception {
        try {
            status.get(2, TimeUnit.SECONDS);
        } catch (ExecutionException ex) {
            return ex;
        } catch (CancellationException ex) {
            throw new AssertionError("cancelled instead of failed", ex);
        }
        throw new AssertionError("status completed normally");
    }

    private static void awaitQuietly(CountDownLatch latch) {
        try {
            latch.await(5, TimeUnit.SECONDS);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
        }
    }
}
