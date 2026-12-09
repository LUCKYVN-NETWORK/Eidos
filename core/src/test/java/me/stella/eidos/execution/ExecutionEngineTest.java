package me.stella.eidos.execution;

import me.stella.eidos.execution.contract.ExecutionMode;
import me.stella.eidos.execution.contract.TaskHandle;
import me.stella.eidos.execution.engine.ResilientExecutionEngine;
import me.stella.eidos.execution.primitive.AtomicSlot;
import me.stella.eidos.execution.primitive.SerialPipeline;
import me.stella.eidos.testsupport.FakeSyncDispatcher;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.net.URL;
import java.net.URLClassLoader;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.*;

class ExecutionEngineTest {

    private FakeSyncDispatcher sync;
    private ResilientExecutionEngine engine;

    @BeforeEach
    void setUp() {
        sync = new FakeSyncDispatcher();
        engine = new ResilientExecutionEngine(Logger.getLogger("ExecutionEngineTest"), sync, 4);
    }

    @AfterEach
    void tearDown() {
        engine.close();
        sync.close();
    }

    @Test
    void dispatchesAcrossSyncAsyncAndVirtualModes() throws Exception {
        String syncThread = engine.supply(ExecutionMode.SYNC, () -> Thread.currentThread().getName()).get(2, TimeUnit.SECONDS);
        String asyncThread = engine.supply(ExecutionMode.ASYNC, () -> Thread.currentThread().getName()).get(2, TimeUnit.SECONDS);
        Boolean isVirtual = engine.supply(ExecutionMode.VIRTUAL, () -> Thread.currentThread().isVirtual()).get(2, TimeUnit.SECONDS);

        assertEquals("FakeServerMain", syncThread);
        assertTrue(asyncThread.startsWith("eidos-async-"));
        assertTrue(isVirtual);
    }

    @Test
    void propagatesContextClassLoaderToVirtualThreads() throws Exception {
        ClassLoader original = Thread.currentThread().getContextClassLoader();
        try (URLClassLoader customLoader = new URLClassLoader(new URL[0], original)) {
            Thread.currentThread().setContextClassLoader(customLoader);
            ClassLoader observed = engine.supply(ExecutionMode.VIRTUAL,
                    () -> Thread.currentThread().getContextClassLoader()).get(2, TimeUnit.SECONDS);
            assertSame(customLoader, observed);
        } finally {
            Thread.currentThread().setContextClassLoader(original);
        }
    }

    @Test
    @SuppressWarnings("removal")
    void deprecatedTransitionStillSwitchesLanes() throws Exception {
        CompletableFuture<String> pipeline = engine.transition(
                engine.supply(ExecutionMode.VIRTUAL, () -> Thread.currentThread().isVirtual()),
                ExecutionMode.SYNC,
                wasVirtual -> {
                    engine.assertMainThread("transition-check");
                    return wasVirtual + "->" + Thread.currentThread().getName();
                }
        );
        assertEquals("true->FakeServerMain", pipeline.get(2, TimeUnit.SECONDS));
    }

    @Test
    void assertMainThreadRejectsWorkerThreads() {
        ExecutionException ex = assertThrows(ExecutionException.class, () ->
                engine.run(ExecutionMode.ASYNC, () -> engine.assertMainThread("bukkit-mutate")).get(2, TimeUnit.SECONDS));
        assertInstanceOf(IllegalStateException.class, ex.getCause());
    }

    @Test
    void fixedRatePreventsOverlapAndSurvivesExceptions() throws Exception {
        AtomicInteger concurrent = new AtomicInteger();
        AtomicInteger maxConcurrent = new AtomicInteger();
        AtomicInteger ticks = new AtomicInteger();
        CountDownLatch threeTicks = new CountDownLatch(3);

        TaskHandle<Void> handle = engine.scheduleAtFixedRate(ExecutionMode.VIRTUAL, Duration.ZERO, Duration.ofMillis(15), () -> {
            int active = concurrent.incrementAndGet();
            maxConcurrent.accumulateAndGet(active, Math::max);
            try {
                int tick = ticks.incrementAndGet();
                if (tick == 1) {
                    throw new IllegalStateException("simulated transient tick failure");
                }
                Thread.sleep(25);
                threeTicks.countDown();
            } catch (InterruptedException ignored) {
                Thread.currentThread().interrupt();
            } finally {
                concurrent.decrementAndGet();
            }
        });

        assertTrue(threeTicks.await(2, TimeUnit.SECONDS));
        handle.cancel(true);
        assertEquals(1, maxConcurrent.get());
    }

    @Test
    void atomicSlotProvideAndCleanupAreAtomic() throws Exception {
        AtomicSlot<String> slot = AtomicSlot.empty();
        AtomicInteger constructions = new AtomicInteger();
        int threads = 16;
        CountDownLatch start = new CountDownLatch(1);
        List<CompletableFuture<String>> futures = new ArrayList<>();

        for (int i = 0; i < threads; i++) {
            final int id = i;
            futures.add(engine.supply(ExecutionMode.VIRTUAL, () -> {
                start.await();
                return slot.provide(() -> {
                    constructions.incrementAndGet();
                    return "winner-" + id;
                });
            }));
        }
        start.countDown();
        String first = futures.get(0).get(2, TimeUnit.SECONDS);
        for (CompletableFuture<String> f : futures) {
            assertEquals(first, f.get(2, TimeUnit.SECONDS));
        }

        AtomicInteger cleanups = new AtomicInteger();
        slot.cleanupAndClear(val -> cleanups.incrementAndGet());
        slot.cleanupAndClear(val -> cleanups.incrementAndGet());
        assertEquals(1, cleanups.get());
        assertFalse(slot.isSet());
    }

    @Test
    void serialPipelinePreservesStrictFifoOrder() throws Exception {
        SerialPipeline pipeline = new SerialPipeline(engine, ExecutionMode.VIRTUAL, Logger.getLogger("SerialPipelineTest"));
        List<Integer> observed = Collections.synchronizedList(new ArrayList<>());
        int total = 500;
        CountDownLatch done = new CountDownLatch(total);

        for (int i = 0; i < total; i++) {
            final int seq = i;
            pipeline.schedule(() -> {
                observed.add(seq);
                done.countDown();
            });
        }

        assertTrue(done.await(3, TimeUnit.SECONDS));
        assertEquals(total, observed.size());
        for (int i = 0; i < total; i++) {
            assertEquals(i, observed.get(i));
        }
    }

    @Test
    void rejectsSubmissionsAfterClose() {
        engine.close();
        CompletableFuture<Void> future = engine.run(ExecutionMode.VIRTUAL, () -> { });
        assertTrue(future.isCompletedExceptionally());
    }
}
