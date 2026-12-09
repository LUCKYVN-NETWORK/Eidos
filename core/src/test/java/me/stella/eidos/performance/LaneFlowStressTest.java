package me.stella.eidos.performance;

import me.stella.eidos.execution.contract.TaskHandle;
import me.stella.eidos.execution.contract.TaskMetrics;
import me.stella.eidos.execution.engine.ResilientExecutionEngine;
import me.stella.eidos.execution.flow.LaneFlow;
import me.stella.eidos.testsupport.FakeSyncDispatcher;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.logging.Level;
import java.util.logging.Logger;

import static me.stella.eidos.execution.contract.ExecutionMode.ASYNC;
import static me.stella.eidos.execution.contract.ExecutionMode.SYNC;
import static me.stella.eidos.execution.contract.ExecutionMode.VIRTUAL;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Concurrency and shutdown stress for {@link LaneFlow}, plus a throughput comparison against chaining
 * {@code thenCompose(supply(...))} per hop.
 */
class LaneFlowStressTest {

    private static final int THREADS = 16;
    private static final int RUNS_PER_THREAD = 2_000;

    private FakeSyncDispatcher sync;
    private ResilientExecutionEngine engine;

    @BeforeEach
    void setUp() {
        Logger logger = Logger.getLogger("LaneFlowStress");
        logger.setLevel(Level.OFF);
        sync = new FakeSyncDispatcher();
        engine = new ResilientExecutionEngine(logger, sync, 4);
    }

    @AfterEach
    void tearDown() {
        engine.close();
        sync.close();
    }

    @Test
    void concurrentRunsOfOneFlowCompleteCorrectlyAndLeaveNoInFlightWork() throws Exception {
        LaneFlow<Integer, Integer> flow = LaneFlow.<Integer>input()
                .thenApply(ASYNC, x -> x + 1)
                .thenApply(ASYNC, x -> x * 3)
                .thenCompose(VIRTUAL, x -> CompletableFuture.supplyAsync(() -> x - 1))
                .thenApply(SYNC, x -> x)
                .thenApply(VIRTUAL, x -> {
                    if (x % 997 == 0) {
                        throw new IllegalStateException("sampled failure");
                    }
                    return x;
                })
                .exceptionally(ASYNC, error -> -1);

        ExecutorService starters = Executors.newFixedThreadPool(THREADS);
        List<List<CompletableFuture<Integer>>> perThread = new ArrayList<>();
        CountDownLatch go = new CountDownLatch(1);
        List<CompletableFuture<Void>> submitted = new ArrayList<>();
        for (int t = 0; t < THREADS; t++) {
            List<CompletableFuture<Integer>> runs = new ArrayList<>(RUNS_PER_THREAD);
            perThread.add(runs);
            int base = t * RUNS_PER_THREAD;
            submitted.add(CompletableFuture.runAsync(() -> {
                awaitQuietly(go);
                for (int i = 0; i < RUNS_PER_THREAD; i++) {
                    runs.add(engine.start(flow, base + i).status());
                }
            }, starters));
        }
        long startNanos = System.nanoTime();
        go.countDown();
        CompletableFuture.allOf(submitted.toArray(CompletableFuture[]::new)).get(30, TimeUnit.SECONDS);

        int failures = 0;
        for (int t = 0; t < THREADS; t++) {
            List<CompletableFuture<Integer>> runs = perThread.get(t);
            for (int i = 0; i < runs.size(); i++) {
                int input = t * RUNS_PER_THREAD + i;
                int expected = (input + 1) * 3 - 1;
                int actual = runs.get(i).get(30, TimeUnit.SECONDS);
                if (expected % 997 == 0) {
                    assertEquals(-1, actual);
                    failures++;
                } else {
                    assertEquals(expected, actual);
                }
            }
        }
        long elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startNanos);
        starters.shutdownNow();

        assertTrue(failures > 0, "sampled failures never reached the handler");
        awaitIdle();
        System.out.printf("[LaneFlowStress] %d runs x 6 items over 4 lane changes in %d ms (%d recovered)%n",
                THREADS * RUNS_PER_THREAD, elapsedMs, failures);
    }

    @Test
    void closingTheEngineMidFlightNeverLeavesARunPending() throws Exception {
        AtomicInteger started = new AtomicInteger();
        LaneFlow<Void, Integer> flow = LaneFlow
                .supply(ASYNC, () -> {
                    started.incrementAndGet();
                    return 1;
                })
                .thenApply(VIRTUAL, x -> x + 1)
                .thenApply(SYNC, x -> x + 1)
                .thenApply(ASYNC, x -> x + 1);

        List<TaskHandle<Integer>> handles = new ArrayList<>();
        for (int i = 0; i < 5_000; i++) {
            handles.add(engine.start(flow));
            if (i == 2_500) {
                engine.close();
            }
        }

        int completed = 0;
        int failed = 0;
        for (TaskHandle<Integer> handle : handles) {
            CompletableFuture<Integer> status = handle.status();
            try {
                assertEquals(4, status.get(10, TimeUnit.SECONDS));
                completed++;
            } catch (java.util.concurrent.ExecutionException | java.util.concurrent.CancellationException ex) {
                failed++;
            }
        }
        assertEquals(handles.size(), completed + failed);
        assertTrue(failed >= 2_499, "runs started after close must fail, failed=" + failed);
        System.out.printf("[LaneFlowStress] close mid-flight: %d completed, %d failed, 0 pending%n", completed, failed);
    }

    @Test
    void reusedFlowIsNotSlowerThanPerHopComposition() throws Exception {
        LaneFlow<Integer, Integer> flow = LaneFlow.<Integer>input()
                .thenApply(ASYNC, x -> x + 1)
                .thenApply(ASYNC, x -> x + 1)
                .thenApply(VIRTUAL, x -> x + 1)
                .thenApply(ASYNC, x -> x + 1);

        int runs = 20_000;
        for (int warm = 0; warm < 3; warm++) {
            timeFlow(flow, runs);
            timeFire(flow, runs);
            timePerHop(runs);
        }
        long flowNanos = timeFlow(flow, runs);
        long fireNanos = timeFire(flow, runs);
        long perHopNanos = timePerHop(runs);

        System.out.printf("[LaneFlowStress] 4 items, %d runs: start %.2f us/run, fire %.2f us/run, per-hop %.2f us/run%n",
                runs, flowNanos / 1_000.0 / runs, fireNanos / 1_000.0 / runs, perHopNanos / 1_000.0 / runs);
        assertTrue(flowNanos <= perHopNanos * 2,
                "LaneFlow regressed: " + flowNanos + " ns vs per-hop " + perHopNanos + " ns");
    }

    private long timeFlow(LaneFlow<Integer, Integer> flow, int runs) throws Exception {
        List<CompletableFuture<Integer>> out = new ArrayList<>(runs);
        long start = System.nanoTime();
        for (int i = 0; i < runs; i++) {
            out.add(engine.start(flow, i).status());
        }
        CompletableFuture.allOf(out.toArray(CompletableFuture[]::new)).get(30, TimeUnit.SECONDS);
        return System.nanoTime() - start;
    }

    private long timeFire(LaneFlow<Integer, Integer> flow, int runs) throws Exception {
        CountDownLatch done = new CountDownLatch(runs);
        LaneFlow<Integer, Void> counted = flow.thenRun(ASYNC, done::countDown);
        long start = System.nanoTime();
        for (int i = 0; i < runs; i++) {
            engine.fire(counted, i);
        }
        assertTrue(done.await(30, TimeUnit.SECONDS), "fire runs did not finish");
        return System.nanoTime() - start;
    }

    private long timePerHop(int runs) throws Exception {
        List<CompletableFuture<Integer>> out = new ArrayList<>(runs);
        long start = System.nanoTime();
        for (int i = 0; i < runs; i++) {
            int input = i;
            out.add(engine.supply(ASYNC, () -> input + 1)
                    .thenCompose(x -> engine.supply(ASYNC, () -> x + 1))
                    .thenCompose(x -> engine.supply(VIRTUAL, () -> x + 1))
                    .thenCompose(x -> engine.supply(ASYNC, () -> x + 1)));
        }
        CompletableFuture.allOf(out.toArray(CompletableFuture[]::new)).get(30, TimeUnit.SECONDS);
        return System.nanoTime() - start;
    }

    private void awaitIdle() throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        TaskMetrics metrics = engine.metrics();
        while ((metrics.executing() != 0 || metrics.awaiting() != 0) && System.nanoTime() < deadline) {
            Thread.sleep(5);
            metrics = engine.metrics();
        }
        assertEquals(0, metrics.executing(), "executing tasks leaked");
        assertEquals(0, metrics.awaiting(), "awaiting tasks leaked");
    }

    private static void awaitQuietly(CountDownLatch latch) {
        try {
            latch.await();
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
        }
    }
}
