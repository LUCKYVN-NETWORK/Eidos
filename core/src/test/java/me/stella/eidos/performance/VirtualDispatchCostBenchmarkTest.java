package me.stella.eidos.performance;

import me.stella.eidos.execution.contract.ExecutionMode;
import me.stella.eidos.execution.engine.ResilientExecutionEngine;
import me.stella.eidos.testsupport.FakeSyncDispatcher;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.lang.management.ManagementFactory;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.logging.Level;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Cost of a {@code VIRTUAL} dispatch to the thread that issues it, measured on the main thread and on a worker.
 */
class VirtualDispatchCostBenchmarkTest {

    private static final int DISPATCHES = 20_000;
    /** Main-thread bytes per VIRTUAL execute(); a direct virtual-thread start costs about 600 B. */
    private static final long MAX_MAIN_BYTES = 200;

    private FakeSyncDispatcher sync;
    private ResilientExecutionEngine engine;

    @BeforeEach
    void setUp() {
        Logger logger = Logger.getLogger("VirtualDispatchCost");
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
    void virtualDispatchCostOnMainAndWorkerThreads() throws Exception {
        long[] main = new long[2];
        for (int round = 0; round < 4; round++) {
            long[] sample = engine.supply(ExecutionMode.SYNC, this::measure).get(30, TimeUnit.SECONDS);
            main = sample;
        }
        long[] worker = new long[2];
        for (int round = 0; round < 4; round++) {
            worker = engine.supply(ExecutionMode.ASYNC, this::measure).get(30, TimeUnit.SECONDS);
        }
        System.out.printf("[VirtualDispatch] main thread: %d B, %.0f ns per dispatch | worker thread: %d B, %.0f ns%n",
                main[0], main[1] / 100.0, worker[0], worker[1] / 100.0);
        assertTrue(main[0] <= MAX_MAIN_BYTES, "main-thread VIRTUAL dispatch regressed: " + main[0] + " B");
    }

    @Test
    void startLatencyFromMainAndWorkerThreads() throws Exception {
        long[] main = engine.supply(ExecutionMode.SYNC, this::latencies).get(60, TimeUnit.SECONDS);
        long[] worker = engine.supply(ExecutionMode.ASYNC, this::latencies).get(60, TimeUnit.SECONDS);
        System.out.printf("[VirtualDispatch] idle start latency p50/p99: main thread (spawner) %.1f/%.1f us | "
                + "worker (direct) %.1f/%.1f us%n", main[0] / 1e3, main[1] / 1e3, worker[0] / 1e3, worker[1] / 1e3);
    }

    /** p50 and p99 nanoseconds from dispatch to the task starting, with idle gaps between dispatches. */
    private long[] latencies() throws Exception {
        int samples = 1_000;
        long[] out = new long[samples];
        for (int i = 0; i < samples + 200; i++) {
            java.util.concurrent.CompletableFuture<Long> started = new java.util.concurrent.CompletableFuture<>();
            long t0 = System.nanoTime();
            engine.execute(ExecutionMode.VIRTUAL, () -> started.complete(System.nanoTime()));
            long elapsed = started.get(5, TimeUnit.SECONDS) - t0;
            if (i >= 200) {
                out[i - 200] = elapsed;
            }
            long until = System.nanoTime() + 200_000;
            while (System.nanoTime() < until) {
                Thread.onSpinWait();
            }
        }
        java.util.Arrays.sort(out);
        return new long[]{out[samples / 2], out[samples * 99 / 100]};
    }

    /** Returns {bytes per dispatch, ns per dispatch * 100}. */
    private long[] measure() throws InterruptedException {
        com.sun.management.ThreadMXBean threads =
                (com.sun.management.ThreadMXBean) ManagementFactory.getThreadMXBean();
        CountDownLatch done = new CountDownLatch(DISPATCHES);
        Runnable task = done::countDown;
        long bytes = threads.getCurrentThreadAllocatedBytes();
        long start = System.nanoTime();
        for (int i = 0; i < DISPATCHES; i++) {
            engine.execute(ExecutionMode.VIRTUAL, task);
        }
        long nanos = System.nanoTime() - start;
        bytes = threads.getCurrentThreadAllocatedBytes() - bytes;
        if (!done.await(30, TimeUnit.SECONDS)) {
            throw new AssertionError("virtual tasks did not all run");
        }
        return new long[]{bytes / DISPATCHES, nanos * 100 / DISPATCHES};
    }
}
