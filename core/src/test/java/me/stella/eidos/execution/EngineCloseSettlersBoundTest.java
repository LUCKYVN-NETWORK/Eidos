package me.stella.eidos.execution;

import me.stella.eidos.execution.contract.ExecutionMode;
import me.stella.eidos.execution.contract.TaskHandle;
import me.stella.eidos.execution.engine.ResilientExecutionEngine;
import me.stella.eidos.testsupport.FakeSyncDispatcher;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Field;
import java.time.Duration;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.logging.Level;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The engine's close-settler registry holds exactly the scheduled tasks that are still live: it returns to its
 * baseline after any number of schedule/run/cancel cycles.
 */
class EngineCloseSettlersBoundTest {

    private FakeSyncDispatcher sync;
    private ResilientExecutionEngine engine;

    @BeforeEach
    void setUp() {
        Logger logger = Logger.getLogger("EngineCloseSettlersBoundTest");
        logger.setLevel(Level.OFF);
        sync = new FakeSyncDispatcher();
        engine = new ResilientExecutionEngine(logger, sync, 2);
    }

    @AfterEach
    void tearDown() {
        engine.close();
        sync.close();
    }

    private int settlers() throws Exception {
        Field f = ResilientExecutionEngine.class.getDeclaredField("closeSettlers");
        f.setAccessible(true);
        return ((Set<?>) f.get(engine)).size();
    }

    @Test
    void settlerRegistryReturnsToBaselineAfterManyScheduleCycles() throws Exception {
        assertEquals(0, settlers(), "fresh engine registers nothing");
        ExecutionMode[] modes = {ExecutionMode.ASYNC, ExecutionMode.VIRTUAL, ExecutionMode.SYNC};
        for (int cycle = 0; cycle < 2_000; cycle++) {
            ExecutionMode mode = modes[cycle % modes.length];
            // pending delayed task cancelled before it fires
            engine.schedule(mode, Duration.ofMinutes(5), () -> { }).cancel();
            // periodic tasks cancelled through their handle
            engine.scheduleAtFixedRate(mode, Duration.ofMinutes(5), Duration.ofMinutes(5), () -> { }).cancel();
            engine.scheduleWithFixedDelay(mode, Duration.ofMinutes(5), Duration.ofMinutes(5), () -> { }).cancel();
        }
        // delayed tasks that fire and run
        CountDownLatch ran = new CountDownLatch(300);
        for (int i = 0; i < 300; i++) {
            engine.schedule(modes[i % modes.length], Duration.ofMillis(1), ran::countDown);
        }
        assertTrue(ran.await(10, TimeUnit.SECONDS));
        assertEquals(0, settlers(), "settlers of cancelled and fired tasks are removed");

        // live periodic tasks are registered once each and released on cancel
        TaskHandle<Void> live = engine.scheduleAtFixedRate(ExecutionMode.ASYNC, Duration.ofMinutes(1), Duration.ofMinutes(1), () -> { });
        TaskHandle<Void> liveDelay = engine.scheduleWithFixedDelay(ExecutionMode.ASYNC, Duration.ofMinutes(1), Duration.ofMinutes(1), () -> { });
        assertEquals(2, settlers());
        live.cancel();
        liveDelay.cancel();
        assertEquals(0, settlers());
    }
}
