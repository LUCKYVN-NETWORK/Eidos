package me.stella.eidos.execution;

import me.stella.eidos.execution.contract.ExecutionMode;
import me.stella.eidos.execution.engine.ResilientExecutionEngine;
import me.stella.eidos.testsupport.FakeSyncDispatcher;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.net.URL;
import java.net.URLClassLoader;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicIntegerArray;
import java.util.logging.Level;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * VIRTUAL dispatches from the main thread go through a spawner thread; these check they still run exactly once,
 * keep their class loader, never lose a wake-up, and settle at close.
 */
class VirtualSpawnerTest {

    private FakeSyncDispatcher sync;
    private ResilientExecutionEngine engine;

    @BeforeEach
    void setUp() {
        Logger logger = Logger.getLogger("VirtualSpawnerTest");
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
    void mainThreadDispatchRunsOnAVirtualThreadWithTheCallersClassLoader() throws Exception {
        ClassLoader original = Thread.currentThread().getContextClassLoader();
        try (URLClassLoader custom = new URLClassLoader(new URL[0], original)) {
            CompletableFuture<Object[]> observed = engine.supply(ExecutionMode.SYNC, () -> {
                Thread main = Thread.currentThread();
                ClassLoader before = main.getContextClassLoader();
                main.setContextClassLoader(custom);
                try {
                    return engine.supply(ExecutionMode.VIRTUAL, () -> new Object[]{
                            Thread.currentThread().isVirtual(), Thread.currentThread().getContextClassLoader()});
                } finally {
                    main.setContextClassLoader(before);
                }
            }).get(2, TimeUnit.SECONDS);

            Object[] result = observed.get(2, TimeUnit.SECONDS);
            assertEquals(Boolean.TRUE, result[0]);
            assertSame(custom, result[1]);
        }
    }

    @Test
    void everyTaskRunsExactlyOnceWithMainAndWorkerProducers() throws Exception {
        int mainTasks = 50_000;
        int workers = 8;
        int perWorker = 10_000;
        int total = mainTasks + workers * perWorker;
        AtomicIntegerArray runs = new AtomicIntegerArray(total);
        CountDownLatch done = new CountDownLatch(total);

        CompletableFuture<Void> fromMain = engine.run(ExecutionMode.SYNC, () -> {
            for (int i = 0; i < mainTasks; i++) {
                int id = i;
                engine.execute(ExecutionMode.VIRTUAL, () -> {
                    runs.incrementAndGet(id);
                    done.countDown();
                });
            }
        });
        List<Thread> producers = new ArrayList<>();
        for (int w = 0; w < workers; w++) {
            int base = mainTasks + w * perWorker;
            Thread producer = new Thread(() -> {
                for (int i = 0; i < perWorker; i++) {
                    int id = base + i;
                    engine.execute(ExecutionMode.VIRTUAL, () -> {
                        runs.incrementAndGet(id);
                        done.countDown();
                    });
                }
            });
            producer.start();
            producers.add(producer);
        }
        fromMain.get(10, TimeUnit.SECONDS);
        for (Thread producer : producers) {
            producer.join();
        }

        assertTrue(done.await(30, TimeUnit.SECONDS), "tasks lost: " + done.getCount());
        for (int i = 0; i < total; i++) {
            assertEquals(1, runs.get(i), "task " + i);
        }
    }

    @Test
    void isolatedDispatchesAfterIdleGapsAlwaysWakeTheSpawner() throws Exception {
        for (int round = 0; round < 2_000; round++) {
            CompletableFuture<Boolean> ran = new CompletableFuture<>();
            engine.execute(ExecutionMode.SYNC, () -> engine.execute(ExecutionMode.VIRTUAL, () -> ran.complete(true)));
            assertTrue(ran.get(1, TimeUnit.SECONDS), "lost wake-up at round " + round);
            long gapNanos = ThreadLocalRandom.current().nextLong(0, 200_000);
            long until = System.nanoTime() + gapNanos;
            while (System.nanoTime() < until) {
                Thread.onSpinWait();
            }
        }
    }

    @Test
    void closeWithQueuedSpawnerTasksLeavesNothingPending() throws Exception {
        int tasks = 20_000;
        AtomicIntegerArray ran = new AtomicIntegerArray(tasks);
        List<CompletableFuture<Integer>> statuses = engine.supply(ExecutionMode.SYNC, () -> {
            List<CompletableFuture<Integer>> out = new ArrayList<>(tasks);
            for (int i = 0; i < tasks; i++) {
                int id = i;
                out.add(engine.supply(ExecutionMode.VIRTUAL, () -> {
                    ran.set(id, 1);
                    return id;
                }));
            }
            engine.close();
            return out;
        }).get(10, TimeUnit.SECONDS);

        int refused = 0;
        for (int i = 0; i < tasks; i++) {
            try {
                assertEquals(i, statuses.get(i).get(5, TimeUnit.SECONDS));
                assertEquals(1, ran.get(i));
            } catch (ExecutionException ex) {
                if (ex.getCause() instanceof RejectedExecutionException) {
                    assertEquals(0, ran.get(i), "refused at close but ran");
                    refused++;
                } else {
                    assertInstanceOf(InterruptedException.class, rootCause(ex));
                }
            }
        }
        System.out.printf("[VirtualSpawner] close with %d queued: %d refused unrun, none pending%n", tasks, refused);
        assertEquals(0, engine.metrics().awaiting(), "awaiting counter leaked");
    }

    private static Throwable rootCause(Throwable t) {
        Throwable current = t;
        while (current.getCause() != null && current.getCause() != current) {
            current = current.getCause();
        }
        return current;
    }
}
