package me.stella.eidos.execution;

import me.stella.eidos.execution.contract.ExecutionMode;
import me.stella.eidos.execution.engine.ResilientExecutionEngine;
import me.stella.eidos.testsupport.FakeSyncDispatcher;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.logging.Handler;
import java.util.logging.Level;
import java.util.logging.LogRecord;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * A plugin's jar closes as soon as its onDisable returns, so {@code close()} must not return while engine
 * tasks are still running, up to its wait limit.
 */
class EngineCloseQuiescenceTest {

    private FakeSyncDispatcher sync;
    private Logger logger;
    private final List<LogRecord> warnings = new CopyOnWriteArrayList<>();
    private final Handler capture = new Handler() {
        @Override
        public void publish(LogRecord record) {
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

    @BeforeEach
    void setUp() {
        sync = new FakeSyncDispatcher();
        logger = Logger.getLogger("EngineCloseQuiescenceTest");
        logger.setUseParentHandlers(false);
        logger.setLevel(Level.ALL);
        logger.addHandler(capture);
    }

    @AfterEach
    void tearDown() {
        logger.removeHandler(capture);
        sync.close();
    }

    @Test
    void closeReturnsOnlyAfterRunningTasksFinish() throws Exception {
        ResilientExecutionEngine engine = new ResilientExecutionEngine(logger, sync, 2, Duration.ofSeconds(5));
        AtomicLong asyncDone = new AtomicLong();
        AtomicLong virtualDone = new AtomicLong();
        CountDownLatch running = new CountDownLatch(2);
        engine.execute(ExecutionMode.ASYNC, () -> {
            running.countDown();
            busyIgnoringInterrupts(300);
            asyncDone.set(System.nanoTime());
        });
        engine.execute(ExecutionMode.VIRTUAL, () -> {
            running.countDown();
            busyIgnoringInterrupts(300);
            virtualDone.set(System.nanoTime());
        });
        assertTrue(running.await(2, TimeUnit.SECONDS));

        engine.close();
        long returned = System.nanoTime();

        assertTrue(asyncDone.get() != 0 && asyncDone.get() <= returned, "close returned before the ASYNC task ended");
        assertTrue(virtualDone.get() != 0 && virtualDone.get() <= returned, "close returned before the VIRTUAL task ended");
        assertTrue(warnings.isEmpty(), "unexpected warning: " + warnings);
    }

    @Test
    void closeGivesUpAfterItsWaitLimitAndWarns() throws Exception {
        ResilientExecutionEngine engine = new ResilientExecutionEngine(logger, sync, 2, Duration.ofMillis(200));
        CountDownLatch running = new CountDownLatch(1);
        engine.execute(ExecutionMode.ASYNC, () -> {
            running.countDown();
            busyIgnoringInterrupts(3_000);
        });
        assertTrue(running.await(2, TimeUnit.SECONDS));

        long start = System.nanoTime();
        engine.close();
        long tookMillis = (System.nanoTime() - start) / 1_000_000;

        assertTrue(tookMillis >= 150 && tookMillis < 2_000, "close took " + tookMillis + " ms");
        assertTrue(warnings.stream().anyMatch(r -> r.getMessage().contains("still running")), "no warning logged");
    }

    @Test
    void closeFromAnEngineThreadDoesNotWaitForItself() throws Exception {
        ResilientExecutionEngine engine = new ResilientExecutionEngine(logger, sync, 2, Duration.ofSeconds(5));
        for (ExecutionMode lane : List.of(ExecutionMode.ASYNC, ExecutionMode.VIRTUAL)) {
            ResilientExecutionEngine target = lane == ExecutionMode.ASYNC
                    ? engine : new ResilientExecutionEngine(logger, sync, 2, Duration.ofSeconds(5));
            CompletableFuture<Long> took = new CompletableFuture<>();
            target.execute(lane, () -> {
                long start = System.nanoTime();
                target.close();
                took.complete((System.nanoTime() - start) / 1_000_000);
            });
            long millis = took.get(10, TimeUnit.SECONDS);
            assertTrue(millis < 1_000, lane + " close from its own thread took " + millis + " ms");
        }
    }

    private static void busyIgnoringInterrupts(long millis) {
        long until = System.nanoTime() + millis * 1_000_000L;
        while (System.nanoTime() < until) {
            Thread.onSpinWait();
        }
    }
}
