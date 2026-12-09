package me.stella.eidos.execution;

import me.stella.eidos.execution.contract.ExecutionMode;
import me.stella.eidos.execution.contract.TaskHandle;
import me.stella.eidos.execution.engine.ResilientExecutionEngine;
import me.stella.eidos.execution.flow.LaneFlow;
import me.stella.eidos.testsupport.FakeSyncDispatcher;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.net.URL;
import java.net.URLClassLoader;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.logging.Handler;
import java.util.logging.LogRecord;
import java.util.logging.Logger;

import static me.stella.eidos.execution.contract.ExecutionMode.ASYNC;
import static me.stella.eidos.execution.contract.ExecutionMode.SYNC;
import static me.stella.eidos.execution.contract.ExecutionMode.VIRTUAL;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class LaneFlowTest {

    private FakeSyncDispatcher sync;
    private ResilientExecutionEngine engine;

    @BeforeEach
    void setUp() {
        sync = new FakeSyncDispatcher();
        engine = new ResilientExecutionEngine(Logger.getLogger("LaneFlowTest"), sync, 4);
    }

    @AfterEach
    void tearDown() {
        engine.close();
        sync.close();
    }

    @Test
    void passesValuesAcrossLanes() throws Exception {
        LaneFlow<Void, String> flow = LaneFlow
                .supply(SYNC, () -> Thread.currentThread().getName())
                .thenApply(VIRTUAL, main -> main + "|" + (Thread.currentThread().isVirtual() ? "virtual" : "platform"))
                .thenApply(ASYNC, soFar -> soFar + "|" + Thread.currentThread().getName().startsWith("eidos-async-"));

        assertEquals("FakeServerMain|virtual|true", engine.start(flow).status().get(2, TimeUnit.SECONDS));
    }

    @Test
    void consecutiveItemsOnOneLaneShareOneThread() throws Exception {
        for (ExecutionMode lane : List.of(ASYNC, VIRTUAL, SYNC)) {
            LaneFlow<Void, Boolean> flow = LaneFlow
                    .supply(lane, Thread::currentThread)
                    .thenApply(lane, first -> first == Thread.currentThread() ? first : null)
                    .thenApply(lane, first -> first == Thread.currentThread());

            assertTrue(engine.start(flow).status().get(2, TimeUnit.SECONDS), lane + " items re-dispatched");
        }
    }

    @Test
    void syncItemReachedOnMainThreadRunsInPlace() throws Exception {
        LaneFlow<Void, String> flow = LaneFlow.supply(SYNC, () -> "in place");

        Boolean doneBeforeReturn = engine.supply(SYNC, () -> engine.start(flow).status().isDone())
                .get(2, TimeUnit.SECONDS);

        assertTrue(doneBeforeReturn);
    }

    @Test
    void thenComposeWaitsForTheStageWithoutBlockingALane() throws Exception {
        CompletableFuture<String> gate = new CompletableFuture<>();
        LaneFlow<String, String> flow = LaneFlow.<String>input()
                .thenCompose(ASYNC, ignored -> gate)
                .thenApply(SYNC, value -> value + "@" + Thread.currentThread().getName());

        TaskHandle<String> handle = engine.start(flow, "unused");
        String asyncLaneFree = engine.supply(ASYNC, () -> "free").get(2, TimeUnit.SECONDS);
        assertEquals("free", asyncLaneFree);
        assertFalse(handle.status().isDone());

        gate.complete("opened");
        assertEquals("opened@FakeServerMain", handle.status().get(2, TimeUnit.SECONDS));
    }

    @Test
    void failureSkipsToNextHandlerAndFlowContinuesAfterIt() throws Exception {
        AtomicInteger skipped = new AtomicInteger();
        LaneFlow<Void, String> flow = LaneFlow
                .<String>supply(ASYNC, () -> {
                    throw new IllegalStateException("boom");
                })
                .thenApply(VIRTUAL, value -> {
                    skipped.incrementAndGet();
                    return value;
                })
                .exceptionally(SYNC, error -> error.getClass().getSimpleName() + " on " + Thread.currentThread().getName())
                .thenApply(ASYNC, value -> value + "!");

        assertEquals("IllegalStateException on FakeServerMain!", engine.start(flow).status().get(2, TimeUnit.SECONDS));
        assertEquals(0, skipped.get());
    }

    @Test
    void handlerIsSkippedWhenNothingFailed() throws Exception {
        AtomicBoolean handled = new AtomicBoolean();
        LaneFlow<Void, String> flow = LaneFlow.supply(ASYNC, () -> "ok")
                .exceptionally(SYNC, error -> {
                    handled.set(true);
                    return "recovered";
                });

        assertEquals("ok", engine.start(flow).status().get(2, TimeUnit.SECONDS));
        assertFalse(handled.get());
    }

    @Test
    void unhandledFailureCompletesWithTheOriginalException() {
        LaneFlow<Void, String> flow = LaneFlow.supply(VIRTUAL, () -> {
            throw new IOException("disk");
        });

        ExecutionException ex = assertThrows(ExecutionException.class,
                () -> engine.start(flow).status().get(2, TimeUnit.SECONDS));
        assertInstanceOf(IOException.class, ex.getCause());
        assertEquals("disk", ex.getCause().getMessage());
    }

    @Test
    void cancelStopsBeforeTheNextItemAndCancelsTheAwaitedStage() throws Exception {
        CompletableFuture<String> gate = new CompletableFuture<>();
        CountDownLatch waiting = new CountDownLatch(1);
        AtomicBoolean ranAfter = new AtomicBoolean();
        LaneFlow<Void, Void> flow = LaneFlow
                .supply(ASYNC, () -> "start")
                .thenCompose(ASYNC, ignored -> {
                    waiting.countDown();
                    return gate;
                })
                .thenRun(ASYNC, () -> ranAfter.set(true));

        TaskHandle<Void> handle = engine.start(flow);
        assertTrue(waiting.await(2, TimeUnit.SECONDS));
        awaitDependent(gate);

        assertTrue(handle.cancel());
        assertTrue(handle.status().isCancelled());
        assertTrue(gate.isCancelled());
        engine.supply(ASYNC, () -> null).get(2, TimeUnit.SECONDS);
        assertFalse(ranAfter.get());
    }

    @Test
    void closedEngineFailsTheRunInsteadOfHanging() {
        engine.close();

        ExecutionException ex = assertThrows(ExecutionException.class,
                () -> engine.start(LaneFlow.supply(ASYNC, () -> 1)).status().get(2, TimeUnit.SECONDS));
        assertInstanceOf(RejectedExecutionException.class, ex.getCause());
    }

    @Test
    void unavailableMainThreadFailsSyncItemsInsteadOfHanging() {
        sync.setAvailable(false);

        ExecutionException ex = assertThrows(ExecutionException.class,
                () -> engine.start(LaneFlow.supply(SYNC, () -> 1)).status().get(2, TimeUnit.SECONDS));
        assertInstanceOf(RejectedExecutionException.class, ex.getCause());
    }

    @Test
    void installsTheStartersClassLoaderAroundEveryItem() throws Exception {
        ClassLoader original = Thread.currentThread().getContextClassLoader();
        try (URLClassLoader custom = new URLClassLoader(new URL[0], original)) {
            Thread.currentThread().setContextClassLoader(custom);
            LaneFlow<Void, List<ClassLoader>> flow = LaneFlow
                    .supply(ASYNC, () -> {
                        List<ClassLoader> seen = new ArrayList<>();
                        seen.add(Thread.currentThread().getContextClassLoader());
                        return seen;
                    })
                    .thenApply(VIRTUAL, seen -> {
                        seen.add(Thread.currentThread().getContextClassLoader());
                        return seen;
                    });

            TaskHandle<List<ClassLoader>> handle = engine.start(flow);
            Thread.currentThread().setContextClassLoader(original);

            List<ClassLoader> seen = handle.status().get(2, TimeUnit.SECONDS);
            assertEquals(2, seen.size());
            seen.forEach(loader -> assertSame(custom, loader));
        } finally {
            Thread.currentThread().setContextClassLoader(original);
        }
    }

    @Test
    void oneFlowServesManyConcurrentRuns() throws Exception {
        LaneFlow<Integer, Integer> flow = LaneFlow.<Integer>input()
                .thenApply(ASYNC, x -> x * 2)
                .thenApply(VIRTUAL, x -> x + 1);

        List<CompletableFuture<Integer>> runs = new ArrayList<>();
        for (int i = 0; i < 1_000; i++) {
            runs.add(engine.start(flow, i).status());
        }
        for (int i = 0; i < runs.size(); i++) {
            assertEquals(i * 2 + 1, runs.get(i).get(5, TimeUnit.SECONDS));
        }
    }

    @Test
    void thenFlowAppendsAnotherFlow() throws Exception {
        LaneFlow<Integer, String> describe = LaneFlow.<Integer>input().thenApply(VIRTUAL, x -> "n=" + x);
        LaneFlow<Void, String> flow = LaneFlow.supply(ASYNC, () -> 41).thenApply(ASYNC, x -> x + 1).thenFlow(describe);

        assertEquals(3, flow.size());
        assertEquals(VIRTUAL, flow.lane(2));
        assertEquals("n=42", engine.start(flow).status().get(2, TimeUnit.SECONDS));
    }

    @Test
    void startAfterRoutesASourceFailureToHandlers() throws Exception {
        LaneFlow<String, String> flow = LaneFlow.<String>input()
                .thenApply(ASYNC, value -> "unreachable")
                .exceptionally(SYNC, error -> "source failed: " + error.getMessage());

        CompletableFuture<String> source = CompletableFuture.failedFuture(new IllegalArgumentException("bad"));

        assertEquals("source failed: bad", engine.startAfter(flow, source).status().get(2, TimeUnit.SECONDS));
    }

    @Test
    void switchLaneAppliesOnceOnTheTargetLane() throws Exception {
        CompletableFuture<String> switched = engine.switchLane(
                engine.supply(VIRTUAL, () -> Thread.currentThread().isVirtual()),
                SYNC,
                wasVirtual -> {
                    engine.assertMainThread("switch-check");
                    return wasVirtual + "->" + Thread.currentThread().getName();
                });

        assertEquals("true->FakeServerMain", switched.get(2, TimeUnit.SECONDS));
    }

    @Test
    void switchLaneFailsWithoutRunningTheFunctionWhenTheSourceFails() {
        AtomicBoolean ran = new AtomicBoolean();
        CompletableFuture<String> switched = engine.switchLane(
                CompletableFuture.<String>failedFuture(new IllegalStateException("upstream")),
                SYNC,
                value -> {
                    ran.set(true);
                    return value;
                });

        ExecutionException ex = assertThrows(ExecutionException.class, () -> switched.get(2, TimeUnit.SECONDS));
        assertEquals("upstream", ex.getCause().getMessage());
        assertFalse(ran.get());
    }

    @Test
    void fireRunsTheFlowWithoutAResultFuture() throws Exception {
        CompletableFuture<String> seen = new CompletableFuture<>();
        LaneFlow<Integer, Void> flow = LaneFlow.<Integer>input()
                .thenApply(ASYNC, x -> x * 2)
                .thenAccept(SYNC, x -> seen.complete(x + "@" + Thread.currentThread().getName()));

        engine.fire(flow, 21);

        assertEquals("42@FakeServerMain", seen.get(2, TimeUnit.SECONDS));
    }

    @Test
    void fireSendsUnhandledFailuresToTheSinkAndHandledOnesNowhere() throws Exception {
        LaneFlow<String, String> failing = LaneFlow.<String>input().thenApply(VIRTUAL, s -> {
            throw new IllegalArgumentException(s);
        });
        CompletableFuture<Throwable> sink = new CompletableFuture<>();
        engine.fire(failing, "boom", sink::complete);
        assertEquals("boom", sink.get(2, TimeUnit.SECONDS).getMessage());

        CompletableFuture<String> recovered = new CompletableFuture<>();
        AtomicBoolean sinkCalled = new AtomicBoolean();
        engine.fire(failing.exceptionally(ASYNC, Throwable::getMessage)
                .thenAccept(ASYNC, recovered::complete), "handled", error -> sinkCalled.set(true));
        assertEquals("handled", recovered.get(2, TimeUnit.SECONDS));
        assertFalse(sinkCalled.get());
    }

    @Test
    void fireReportsRejectionToTheSinkWhenTheEngineIsClosed() throws Exception {
        engine.close();
        CompletableFuture<Throwable> sink = new CompletableFuture<>();

        engine.fire(LaneFlow.<Void>input().thenRun(ASYNC, () -> { }), null, sink::complete);

        assertInstanceOf(RejectedExecutionException.class, sink.get(2, TimeUnit.SECONDS));
    }

    @Test
    void fireWithoutASinkLogsThroughTheEngine() throws Exception {
        CompletableFuture<LogRecord> logged = new CompletableFuture<>();
        Logger logger = Logger.getLogger("LaneFlowTest.fire");
        logger.setUseParentHandlers(false);
        Handler handler = new Handler() {
            @Override
            public void publish(LogRecord record) {
                logged.complete(record);
            }

            @Override
            public void flush() {
            }

            @Override
            public void close() {
            }
        };
        logger.addHandler(handler);
        try (FakeSyncDispatcher localSync = new FakeSyncDispatcher();
             ResilientExecutionEngine local = new ResilientExecutionEngine(logger, localSync, 1)) {
            local.fire(LaneFlow.run(ASYNC, () -> {
                throw new IllegalStateException("unhandled");
            }));

            LogRecord record = logged.get(2, TimeUnit.SECONDS);
            assertEquals("unhandled", record.getThrown().getMessage());
        } finally {
            logger.removeHandler(handler);
        }
    }

    private static void awaitDependent(CompletableFuture<?> stage) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(2);
        while (stage.getNumberOfDependents() == 0 && System.nanoTime() < deadline) {
            Thread.sleep(1);
        }
        assertTrue(stage.getNumberOfDependents() > 0, "run never started waiting on the stage");
    }
}
