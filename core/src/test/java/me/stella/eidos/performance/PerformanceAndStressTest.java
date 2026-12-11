package me.stella.eidos.performance;

import me.stella.eidos.api.ScopeId;
import me.stella.eidos.effects.particle.PacketParticleDispatcher;
import me.stella.eidos.effects.sound.PacketSoundDispatcher;
import me.stella.eidos.effects.particle.ParticleRequest;
import me.stella.eidos.effects.sound.SoundPriority;
import me.stella.eidos.effects.sound.SoundRequest;
import me.stella.eidos.execution.contract.ExecutionMode;
import me.stella.eidos.execution.engine.ResilientExecutionEngine;
import me.stella.eidos.execution.primitive.SerialPipeline;
import me.stella.eidos.platform.bridge.ClientProtocolGate;
import me.stella.eidos.platform.network.PacketFrame;
import me.stella.eidos.platform.network.PacketFrameCoordinator;
import me.stella.eidos.platform.spatial.PlayerSnapshot;
import me.stella.eidos.platform.spatial.PlayerSpatialIndex;
import me.stella.eidos.runtime.model.ArmorStandState;
import me.stella.eidos.runtime.model.EntityPosition;
import me.stella.eidos.runtime.entity.VirtualArmorStandEntity;
import me.stella.eidos.runtime.tracking.VirtualEntityManager;
import me.stella.eidos.testsupport.FakePlatformBridge;
import me.stella.eidos.testsupport.FakeSyncDispatcher;
import org.bukkit.Particle;
import org.bukkit.SoundCategory;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Baseline performance benchmarks and concurrency stress tests enforcing AGENTS.md standards.
 */
class PerformanceAndStressTest {

    private FakeSyncDispatcher sync;
    private ResilientExecutionEngine engine;
    private FakePlatformBridge bridge;
    private PlayerSpatialIndex spatialIndex;
    private PacketFrameCoordinator frameCoordinator;

    @BeforeEach
    void setUp() {
        sync = new FakeSyncDispatcher();
        engine = new ResilientExecutionEngine(Logger.getLogger("PerfTest"), sync, 4);
        bridge = new FakePlatformBridge();
        spatialIndex = new PlayerSpatialIndex(bridge, engine, Logger.getLogger("PerfTest"));
        frameCoordinator = new PacketFrameCoordinator(bridge, engine, spatialIndex, Logger.getLogger("PerfTest"));
    }

    @AfterEach
    void tearDown() {
        frameCoordinator.clearAllPipelines();
        spatialIndex.shutdown();
        engine.close();
        sync.close();
    }

    @Test
    void spatialIndexHighPopulationBenchmark() {
        UUID worldA = UUID.randomUUID();
        UUID worldB = UUID.randomUUID();
        Map<UUID, PlayerSnapshot> map = new HashMap<>(1024);
        for (int i = 0; i < 500; i++) {
            UUID id = UUID.randomUUID();
            UUID world = (i % 4 == 0) ? worldB : worldA;
            double x = ThreadLocalRandom.current().nextDouble(-512.0, 512.0);
            double y = ThreadLocalRandom.current().nextDouble(0.0, 256.0);
            double z = ThreadLocalRandom.current().nextDouble(-512.0, 512.0);
            map.put(id, new PlayerSnapshot(id, world, x, y, z, bridge.createHandle(id)));
        }
        spatialIndex.setSnapshot(map);

        double radius = 48.0;
        double radiusSq = radius * radius;
        // Warmup + parity check
        for (int i = 0; i < 50; i++) {
            double qx = ThreadLocalRandom.current().nextDouble(-512.0, 512.0);
            double qz = ThreadLocalRandom.current().nextDouble(-512.0, 512.0);
            Set<UUID> expected = new HashSet<>();
            for (PlayerSnapshot pt : map.values()) {
                if (pt.worldId().equals(worldA)) {
                    double dx = pt.x() - qx;
                    double dy = pt.y() - 64.0;
                    double dz = pt.z() - qz;
                    if (dx * dx + dy * dy + dz * dz <= radiusSq) {
                        expected.add(pt.playerId());
                    }
                }
            }
            assertEquals(expected, Set.copyOf(spatialIndex.nearby(worldA, qx, 64.0, qz, radius)));
        }

        int queries = 1_000;
        long startNanos = System.nanoTime();
        long totalMatches = 0;
        for (int i = 0; i < queries; i++) {
            double qx = (i % 32) * 16.0 - 256.0;
            double qz = (i / 32.0) * 16.0 - 256.0;
            totalMatches += spatialIndex.nearby(worldA, qx, 64.0, qz, radius).size();
        }
        long elapsedNanos = System.nanoTime() - startNanos;
        double avgMillis = (elapsedNanos / 1_000_000.0) / queries;
        assertTrue(totalMatches >= 0);
        assertTrue(avgMillis < 1.0, "Average spatial query exceeded 1.0 ms: " + avgMillis + " ms");
    }

    @Test
    void packetFrameCoalescingBudget() throws Exception {
        UUID world = UUID.randomUUID();
        List<UUID> viewers = new ArrayList<>(200);
        Map<UUID, PlayerSnapshot> map = new HashMap<>(400);
        for (int i = 0; i < 200; i++) {
            UUID id = UUID.randomUUID();
            viewers.add(id);
            map.put(id, new PlayerSnapshot(id, world, 0, 64, 0, bridge.createHandle(id)));
        }
        spatialIndex.setSnapshot(map);

        PacketParticleDispatcher particles = new PacketParticleDispatcher(
                bridge, spatialIndex, engine, frameCoordinator, ExecutionMode.VIRTUAL
        );

        List<CompletableFuture<Integer>> futures = new ArrayList<>(5);
        try (PacketFrame ignored = frameCoordinator.openFrame()) {
            for (int i = 0; i < 5; i++) {
                final int id = i;
                assertTrue(frameCoordinator.addOrdered(viewers, () -> List.of(
                        new FakePlatformBridge.PacketRecord("ENTITY_OP", id, "delta")
                )));
            }
            for (int i = 0; i < 5; i++) {
                futures.add(particles.deliverBatch(world, 0, 64, 0, List.of(ParticleRequest.of(Particle.FLAME, 2, 0, 0, 0, 0.01f)), 32.0));
            }
        }
        for (CompletableFuture<Integer> f : futures) {
            assertEquals(200, f.get(3, TimeUnit.SECONDS));
        }

        long deadline = System.currentTimeMillis() + 3000;
        while (frameCoordinator.deliveredSends() < 200 && System.currentTimeMillis() < deadline) {
            Thread.sleep(10);
        }
        assertEquals(200L, frameCoordinator.deliveredSends());
        assertEquals(2000L, frameCoordinator.deliveredPackets());
        assertEquals(1L, bridge.coalesceCalls());
        particles.shutdown();
    }

    @Test
    void serialPipelineHighThroughputFifoStress() throws Exception {
        SerialPipeline pipeline = new SerialPipeline(engine, ExecutionMode.VIRTUAL, Logger.getLogger("PerfTest"));
        int total = 10_000;
        List<Integer> observed = Collections.synchronizedList(new ArrayList<>(total));
        CountDownLatch done = new CountDownLatch(total);

        for (int i = 0; i < total; i++) {
            final int seq = i;
            pipeline.schedule(() -> {
                observed.add(seq);
                done.countDown();
            });
        }

        assertTrue(done.await(5, TimeUnit.SECONDS));
        assertEquals(total, observed.size());
        for (int i = 0; i < total; i++) {
            assertEquals(i, observed.get(i));
        }
    }

    @Test
    void virtualEntityConcurrentChurnStress() throws Exception {
        VirtualEntityManager manager = new VirtualEntityManager(
                bridge, engine, spatialIndex, frameCoordinator, new ClientProtocolGate(),
                25, ExecutionMode.VIRTUAL
        );
        UUID worldA = UUID.randomUUID();
        UUID worldB = UUID.randomUUID();
        List<UUID> viewers = new ArrayList<>(50);
        Map<UUID, PlayerSnapshot> map = new HashMap<>(100);
        for (int i = 0; i < 50; i++) {
            UUID id = UUID.randomUUID();
            viewers.add(id);
            map.put(id, new PlayerSnapshot(id, worldA, i, 64, 0, bridge.createHandle(id)));
        }
        spatialIndex.setSnapshot(map);

        int workers = 16;
        CountDownLatch start = new CountDownLatch(1);
        CountDownLatch done = new CountDownLatch(workers);
        AtomicInteger errors = new AtomicInteger();

        for (int w = 0; w < workers; w++) {
            final int workerId = w;
            engine.execute(ExecutionMode.VIRTUAL, () -> {
                try {
                    start.await();
                    for (int i = 0; i < 12; i++) {
                        VirtualArmorStandEntity entity = manager.createArmorStand(ScopeId.RUNTIME, 
                                EntityPosition.of(worldA, workerId * 2.0, 64, i), ArmorStandState.DEFAULT
                        );
                        UUID v1 = viewers.get((workerId + i) % viewers.size());
                        UUID v2 = viewers.get((workerId + i + 7) % viewers.size());
                        entity.addViewer(v1);
                        entity.addViewer(v2);
                        entity.setPositionFast(EntityPosition.of(worldA, workerId * 2.0 + 0.5, 65, i));
                        entity.setState(ArmorStandState.builder().small(true).build());
                        if (i % 3 == 0) {
                            entity.destroy();
                        }
                    }
                    if (workerId % 4 == 0) {
                        UUID churnViewer = viewers.get(workerId);
                        spatialIndex.setSnapshot(updateWorld(map, churnViewer, worldB));
                        manager.handlePlayerWorldOrRespawn(churnViewer);
                    }
                } catch (Throwable t) {
                    errors.incrementAndGet();
                } finally {
                    done.countDown();
                }
            });
        }

        start.countDown();
        assertTrue(done.await(10, TimeUnit.SECONDS));
        assertEquals(0, errors.get());

        manager.despawnAll();
        assertEquals(0, manager.activeCount());
    }

    @Test
    void soundDispatcherBurstFloodStress() throws Exception {
        UUID world = UUID.randomUUID();
        List<UUID> viewers = new ArrayList<>(20);
        Map<UUID, PlayerSnapshot> map = new HashMap<>(40);
        for (int i = 0; i < 20; i++) {
            UUID id = UUID.randomUUID();
            viewers.add(id);
            map.put(id, new PlayerSnapshot(id, world, i, 64, 0, bridge.createHandle(id)));
        }
        spatialIndex.setSnapshot(map);

        AtomicLong clock = new AtomicLong(100_000L);
        PacketSoundDispatcher dispatcher = new PacketSoundDispatcher(
                bridge, spatialIndex, engine, Logger.getLogger("PerfTest"),
                ExecutionMode.VIRTUAL, 500, clock::get, false
        );

        int threads = 16;
        int perThread = 625; // 10,000 total dispatches
        CountDownLatch start = new CountDownLatch(1);
        CountDownLatch done = new CountDownLatch(threads);
        AtomicInteger errors = new AtomicInteger();

        for (int t = 0; t < threads; t++) {
            final int tid = t;
            engine.execute(ExecutionMode.VIRTUAL, () -> {
                try {
                    start.await();
                    for (int i = 0; i < perThread; i++) {
                        SoundPriority priority = (i % 20 == 0) ? SoundPriority.CRITICAL : SoundPriority.AMBIENT;
                        dispatcher.dispense(
                                world, (tid * 3.0) + (i % 10), 64.0, (i % 50) * 1.5,
                                SoundRequest.ofKey("custom:burst_" + (i % 600), 1.0f, 1.0f).withCategory(SoundCategory.AMBIENT).withPriority(priority),
                                64.0
                        );
                    }
                } catch (Throwable t1) {
                    errors.incrementAndGet();
                } finally {
                    done.countDown();
                }
            });
        }

        start.countDown();
        assertTrue(done.await(5, TimeUnit.SECONDS));
        assertEquals(0, errors.get());

        dispatcher.flushNow();
        assertEquals(0, dispatcher.pendingCount());
        assertTrue(dispatcher.dispatchedPackets() > 0);
        for (UUID viewer : viewers) {
            dispatcher.forgetPlayer(viewer);
        }
        dispatcher.shutdown();
    }

    private static Map<UUID, PlayerSnapshot> updateWorld(Map<UUID, PlayerSnapshot> base, UUID player, UUID newWorld) {
        Map<UUID, PlayerSnapshot> copy = new HashMap<>(base);
        PlayerSnapshot old = copy.get(player);
        if (old != null) {
            copy.put(player, new PlayerSnapshot(player, newWorld, old.x(), old.y(), old.z(), old.connectionHandle()));
        }
        return copy;
    }
}
