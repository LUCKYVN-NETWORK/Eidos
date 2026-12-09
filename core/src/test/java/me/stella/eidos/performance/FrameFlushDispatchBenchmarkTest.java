package me.stella.eidos.performance;

import me.stella.eidos.execution.engine.ResilientExecutionEngine;
import me.stella.eidos.platform.network.PacketFrame;
import me.stella.eidos.platform.network.PacketFrameCoordinator;
import me.stella.eidos.platform.network.PacketPriority;
import me.stella.eidos.platform.spatial.PlayerSpatialIndex;
import me.stella.eidos.testsupport.FakePlatformBridge;
import me.stella.eidos.testsupport.FakeSyncDispatcher;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.lang.management.ManagementFactory;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.logging.Level;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Bytes the frame-closing thread (normally the main thread) allocates to hand one packet frame to the
 * virtual lane. Packets, ops and frame bookkeeping are identical across dispatch strategies; only the
 * hand-off differs.
 */
class FrameFlushDispatchBenchmarkTest {

    private static final int FRAMES = 20_000;
    /** Upper bound for the caller-side cost of one frame open + one area op + close. */
    private static final long MAX_CALLER_BYTES_PER_FRAME = 1_100;

    private FakeSyncDispatcher sync;
    private ResilientExecutionEngine engine;
    private PlayerSpatialIndex spatialIndex;
    private PacketFrameCoordinator coordinator;

    @BeforeEach
    void setUp() {
        Logger logger = Logger.getLogger("FrameFlushBench");
        logger.setLevel(Level.OFF);
        sync = new FakeSyncDispatcher();
        engine = new ResilientExecutionEngine(logger, sync, 4);
        FakePlatformBridge bridge = new FakePlatformBridge();
        spatialIndex = new PlayerSpatialIndex(bridge, engine, logger);
        coordinator = new PacketFrameCoordinator(bridge, engine, spatialIndex, logger);
    }

    @AfterEach
    void tearDown() {
        coordinator.clearAllPipelines();
        spatialIndex.shutdown();
        engine.close();
        sync.close();
    }

    @Test
    void callerThreadAllocationPerFrame() throws Exception {
        com.sun.management.ThreadMXBean threads =
                (com.sun.management.ThreadMXBean) ManagementFactory.getThreadMXBean();
        UUID world = UUID.randomUUID();
        List<Object> packets = List.of(new FakePlatformBridge.PacketRecord("P", 1, "x"));

        runFrames(world, packets, FRAMES);
        long before = threads.getCurrentThreadAllocatedBytes();
        CompletableFuture<Integer> last = runFrames(world, packets, FRAMES);
        long perFrame = (threads.getCurrentThreadAllocatedBytes() - before) / FRAMES;
        last.get(5, TimeUnit.SECONDS);

        System.out.printf("[FrameFlush] caller thread allocates %d B per frame (open + 1 area op + close)%n", perFrame);
        assertTrue(perFrame <= MAX_CALLER_BYTES_PER_FRAME, "caller-side frame cost regressed: " + perFrame + " B");
    }

    private CompletableFuture<Integer> runFrames(UUID world, List<Object> packets, int frames) {
        CompletableFuture<Integer> last = null;
        for (int i = 0; i < frames; i++) {
            try (PacketFrame frame = coordinator.openFrame()) {
                last = coordinator.addArea(world, 0, 64, 0, 16, PacketPriority.COSMETIC, () -> packets);
            }
        }
        return last;
    }

}
