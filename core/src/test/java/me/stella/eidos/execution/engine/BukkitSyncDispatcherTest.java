package me.stella.eidos.execution.engine;

import me.stella.eidos.execution.contract.ExecutionMode;
import me.stella.eidos.execution.contract.TaskHandle;
import me.stella.eidos.execution.flow.LaneFlow;
import org.bukkit.scheduler.BukkitTask;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Proxy;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicIntegerArray;
import java.util.logging.Level;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Drain-queue behaviour of {@link BukkitSyncDispatcher} against a fake main thread that, like Bukkit, runs
 * scheduled tasks one tick later and drops pending ones when the plugin is disabled.
 */
class BukkitSyncDispatcherTest {

    private FakeMainThread main;
    private BukkitSyncDispatcher dispatcher;

    @BeforeEach
    void setUp() {
        main = new FakeMainThread();
        dispatcher = new BukkitSyncDispatcher(main);
    }

    @AfterEach
    void tearDown() {
        main.close();
    }

    @Test
    void offThreadHopsRunOnTheMainThreadInOrderThroughFewSchedulerTasks() throws Exception {
        int producers = 16;
        int perProducer = 5_000;
        int[][] seen = new int[producers][perProducer];
        AtomicIntegerArray next = new AtomicIntegerArray(producers);
        AtomicInteger offMain = new AtomicInteger();
        List<CompletableFuture<Void>> all = new ArrayList<>();
        ExecutorService pool = Executors.newFixedThreadPool(producers);
        List<CompletableFuture<List<CompletableFuture<Void>>>> batches = new ArrayList<>();
        for (int p = 0; p < producers; p++) {
            int producer = p;
            batches.add(CompletableFuture.supplyAsync(() -> {
                List<CompletableFuture<Void>> out = new ArrayList<>(perProducer);
                for (int i = 0; i < perProducer; i++) {
                    int seq = i;
                    out.add(dispatcher.runSync(() -> {
                        if (!main.isPrimaryThread()) {
                            offMain.incrementAndGet();
                        }
                        seen[producer][next.getAndIncrement(producer)] = seq;
                    }));
                }
                return out;
            }, pool));
        }
        for (CompletableFuture<List<CompletableFuture<Void>>> batch : batches) {
            all.addAll(batch.get(30, TimeUnit.SECONDS));
        }
        CompletableFuture.allOf(all.toArray(CompletableFuture[]::new)).get(30, TimeUnit.SECONDS);
        pool.shutdown();

        assertEquals(0, offMain.get());
        for (int p = 0; p < producers; p++) {
            for (int i = 0; i < perProducer; i++) {
                assertEquals(i, seen[p][i], "producer " + p + " out of order");
            }
        }
        int hops = producers * perProducer;
        System.out.printf("[SyncDrain] %d off-thread hops used %d scheduler tasks%n", hops, main.runTaskCalls.get());
        assertTrue(main.runTaskCalls.get() < hops / 10, "drain did not batch: " + main.runTaskCalls.get());
    }

    @Test
    void mainThreadCallersRunInPlace() throws Exception {
        CompletableFuture<Integer> result = main.call(() -> dispatcher.callSync(() -> 7)).get(2, TimeUnit.SECONDS);
        assertTrue(result.isDone());
        assertEquals(7, result.get());
        assertEquals(0, main.runTaskCalls.get());
    }

    @Test
    void aFailingTaskDoesNotStopTheRestOfTheDrain() throws Exception {
        main.pause();
        CompletableFuture<Void> failing = dispatcher.runSync(() -> {
            throw new IllegalStateException("boom");
        });
        CompletableFuture<Integer> after = dispatcher.callSync(() -> 2);
        main.resume();

        ExecutionException ex = assertFailsWithin(failing);
        assertInstanceOf(IllegalStateException.class, ex.getCause());
        assertEquals(2, after.get(2, TimeUnit.SECONDS));
    }

    @Test
    void workQueuedDuringADrainWaitsForTheNextTick() throws Exception {
        int generations = 200;
        AtomicInteger runs = new AtomicInteger();
        CountDownLatch done = new CountDownLatch(1);
        Runnable[] self = new Runnable[1];
        self[0] = () -> {
            if (runs.incrementAndGet() < generations) {
                // Re-queued from a worker so it goes through the queue, not the in-place path.
                CompletableFuture.runAsync(() -> dispatcher.runSync(self[0]));
            } else {
                done.countDown();
            }
        };
        dispatcher.runSync(self[0]);

        assertTrue(done.await(10, TimeUnit.SECONDS));
        assertEquals(generations, main.runTaskCalls.get(), "each generation should need its own drain");
    }

    @Test
    void shutdownFailsQueuedAndScheduledWorkThatBukkitDropped() throws Exception {
        main.pause();
        AtomicInteger ran = new AtomicInteger();
        List<CompletableFuture<?>> queued = new ArrayList<>();
        for (int i = 0; i < 1_000; i++) {
            queued.add(dispatcher.callSync(ran::incrementAndGet));
        }
        TaskHandle<Void> delayed = dispatcher.scheduleSync(Duration.ofSeconds(30), ran::incrementAndGet);
        TaskHandle<Void> periodic = dispatcher.scheduleSyncAtFixedRate(Duration.ofSeconds(30), Duration.ofSeconds(1),
                ran::incrementAndGet);

        main.disablePlugin();
        dispatcher.markShuttingDown();
        main.resume();

        for (CompletableFuture<?> status : queued) {
            assertInstanceOf(RejectedExecutionException.class, assertFailsWithin(status).getCause());
        }
        assertInstanceOf(RejectedExecutionException.class, assertFailsWithin(delayed.status()).getCause());
        assertInstanceOf(RejectedExecutionException.class, assertFailsWithin(periodic.status()).getCause());
        assertEquals(0, ran.get());
        assertFalse(dispatcher.isAvailable());
        assertInstanceOf(IllegalStateException.class, assertFailsWithin(dispatcher.runSync(() -> { })).getCause());
    }

    @Test
    void scheduledTaskCancelReportsWhetherItStoppedTheTask() throws Exception {
        TaskHandle<Void> pending = dispatcher.scheduleSync(Duration.ofSeconds(30), () -> { });
        assertTrue(pending.cancel());
        assertTrue(pending.status().isCancelled());

        TaskHandle<Void> immediate = dispatcher.scheduleSync(Duration.ZERO, () -> { });
        immediate.status().get(2, TimeUnit.SECONDS);
        assertFalse(immediate.cancel(), "cancel after the task ran");
    }

    /** Producers race shutdown: each hop either ran and succeeded, or did not run and failed. */
    @Test
    void hopsRacingShutdownAreExact() throws Exception {
        int producers = 8;
        int perProducer = 500;
        for (int round = 0; round < 20; round++) {
            try (FakeMainThread host = new FakeMainThread()) {
                BukkitSyncDispatcher racing = new BukkitSyncDispatcher(host);
                AtomicIntegerArray ran = new AtomicIntegerArray(producers * perProducer);
                List<List<CompletableFuture<Void>>> outputs = new ArrayList<>();
                List<Thread> threads = new ArrayList<>();
                for (int p = 0; p < producers; p++) {
                    List<CompletableFuture<Void>> mine = new ArrayList<>(perProducer);
                    outputs.add(mine);
                    int base = p * perProducer;
                    Thread thread = new Thread(() -> {
                        for (int i = 0; i < perProducer; i++) {
                            int id = base + i;
                            mine.add(racing.runSync(() -> ran.set(id, 1)));
                        }
                    });
                    threads.add(thread);
                    thread.start();
                }
                Thread.sleep(round % 3);
                host.disablePlugin();
                racing.markShuttingDown();
                for (Thread thread : threads) {
                    thread.join();
                }

                for (int p = 0; p < producers; p++) {
                    List<CompletableFuture<Void>> mine = outputs.get(p);
                    for (int i = 0; i < perProducer; i++) {
                        int id = p * perProducer + i;
                        try {
                            mine.get(i).get(5, TimeUnit.SECONDS);
                            assertEquals(1, ran.get(id), "succeeded without running");
                        } catch (ExecutionException ex) {
                            assertEquals(0, ran.get(id), "failed but ran");
                        }
                    }
                }
            }
        }
    }

    /** A LaneFlow waiting on a SYNC hop settles when shutdown drops the hop. */
    @Test
    void laneFlowWaitingOnADroppedSyncHopSettles() throws Exception {
        Logger logger = Logger.getLogger("BukkitSyncDispatcherTest");
        logger.setLevel(Level.OFF);
        try (ResilientExecutionEngine engine = new ResilientExecutionEngine(logger, dispatcher, 2)) {
            main.pause();
            CompletableFuture<Integer> result = engine.start(
                    LaneFlow.supply(ExecutionMode.ASYNC, () -> 1).thenApply(ExecutionMode.SYNC, x -> x + 1)).status();
            Thread.sleep(50);
            main.disablePlugin();
            engine.markShuttingDown();
            main.resume();

            assertInstanceOf(RejectedExecutionException.class, assertFailsWithin(result).getCause());
        }
    }

    private static ExecutionException assertFailsWithin(CompletableFuture<?> status) throws Exception {
        try {
            status.get(5, TimeUnit.SECONDS);
        } catch (ExecutionException ex) {
            return ex;
        }
        throw new AssertionError("completed normally");
    }

    /** Single-threaded main thread; tasks scheduled with Bukkit-like next-tick semantics. */
    static final class FakeMainThread implements BukkitSyncDispatcher.MainThreadHost, AutoCloseable {

        final AtomicInteger runTaskCalls = new AtomicInteger();
        private final ScheduledExecutorService thread;
        private final List<ScheduledFuture<?>> pending = new java.util.concurrent.CopyOnWriteArrayList<>();
        private volatile Thread mainThread;
        private volatile boolean enabled = true;
        private volatile CountDownLatch gate = new CountDownLatch(0);

        FakeMainThread() {
            thread = Executors.newSingleThreadScheduledExecutor(r -> {
                Thread t = new Thread(r, "FakeBukkitMain");
                mainThread = t;
                return t;
            });
            thread.execute(() -> { });
        }

        <T> CompletableFuture<T> call(java.util.concurrent.Callable<T> task) {
            CompletableFuture<T> out = new CompletableFuture<>();
            thread.execute(() -> {
                try {
                    out.complete(task.call());
                } catch (Throwable t) {
                    out.completeExceptionally(t);
                }
            });
            return out;
        }

        /** Blocks the main thread until {@link #resume()}, so queued work stays queued. */
        void pause() throws Exception {
            CountDownLatch blocked = new CountDownLatch(1);
            CountDownLatch release = new CountDownLatch(1);
            gate = release;
            thread.execute(() -> {
                blocked.countDown();
                try {
                    release.await();
                } catch (InterruptedException ex) {
                    Thread.currentThread().interrupt();
                }
            });
            assertTrue(blocked.await(2, TimeUnit.SECONDS));
        }

        void resume() {
            gate.countDown();
        }

        /** Like Bukkit at plugin disable: pending tasks are cancelled and new ones refused. */
        void disablePlugin() {
            enabled = false;
            for (ScheduledFuture<?> future : pending) {
                future.cancel(false);
            }
        }

        @Override
        public boolean isPrimaryThread() {
            return Thread.currentThread() == mainThread;
        }

        @Override
        public boolean isEnabled() {
            return enabled;
        }

        @Override
        public String name() {
            return "FakePlugin";
        }

        @Override
        public BukkitTask runTask(Runnable task) {
            runTaskCalls.incrementAndGet();
            return runTaskLater(task, 0);
        }

        @Override
        public BukkitTask runTaskLater(Runnable task, long delayTicks) {
            if (!enabled) {
                throw new IllegalStateException("Plugin attempted to register task while disabled");
            }
            ScheduledFuture<?> future = thread.schedule(task, Math.max(1, delayTicks), TimeUnit.MILLISECONDS);
            pending.removeIf(java.util.concurrent.Future::isDone);
            pending.add(future);
            return taskOf(future);
        }

        @Override
        public BukkitTask runTaskTimer(Runnable task, long delayTicks, long periodTicks) {
            if (!enabled) {
                throw new IllegalStateException("Plugin attempted to register task while disabled");
            }
            ScheduledFuture<?> future = thread.scheduleAtFixedRate(task, Math.max(1, delayTicks), periodTicks,
                    TimeUnit.MILLISECONDS);
            pending.add(future);
            return taskOf(future);
        }

        @Override
        public void warn(String message, Throwable failure) {
        }

        private static BukkitTask taskOf(ScheduledFuture<?> future) {
            return (BukkitTask) Proxy.newProxyInstance(BukkitTask.class.getClassLoader(), new Class<?>[]{BukkitTask.class},
                    (proxy, method, args) -> switch (method.getName()) {
                        case "cancel" -> {
                            future.cancel(false);
                            yield null;
                        }
                        case "isCancelled" -> future.isCancelled();
                        case "isSync" -> true;
                        case "getTaskId" -> 1;
                        case "hashCode" -> System.identityHashCode(proxy);
                        case "equals" -> proxy == args[0];
                        default -> null;
                    });
        }

        @Override
        public void close() {
            resume();
            thread.shutdownNow();
        }
    }
}
