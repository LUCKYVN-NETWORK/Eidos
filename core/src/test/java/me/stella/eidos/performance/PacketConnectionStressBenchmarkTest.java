package me.stella.eidos.performance;

import me.stella.eidos.api.ScopeId;
import me.stella.eidos.effects.particle.PacketParticleDispatcher;
import me.stella.eidos.effects.sound.PacketSoundDispatcher;
import me.stella.eidos.effects.particle.ParticleRequest;
import me.stella.eidos.effects.particle.PositionedParticle;
import me.stella.eidos.effects.sound.SoundPriority;
import me.stella.eidos.effects.sound.SoundRequest;
import me.stella.eidos.execution.contract.ExecutionMode;
import me.stella.eidos.execution.engine.ResilientExecutionEngine;
import me.stella.eidos.platform.bridge.ClientProtocolGate;
import me.stella.eidos.platform.network.ConnectionTrafficShaper;
import me.stella.eidos.platform.network.PacketFrame;
import me.stella.eidos.platform.network.PacketFrameCoordinator;
import me.stella.eidos.platform.network.PacketPriority;
import me.stella.eidos.platform.network.SwiftNetworkProfile;
import me.stella.eidos.platform.network.ViewerBackpressure;
import me.stella.eidos.platform.spatial.PlayerSnapshot;
import me.stella.eidos.platform.spatial.PlayerSpatialIndex;
import me.stella.eidos.platform.network.TrafficShaperConfig;
import me.stella.eidos.runtime.model.ArmorStandState;
import me.stella.eidos.runtime.model.DisplayAppearance;
import me.stella.eidos.runtime.model.EntityPosition;
import me.stella.eidos.runtime.model.Transform;
import me.stella.eidos.runtime.entity.VirtualArmorStandEntity;
import me.stella.eidos.runtime.entity.VirtualDisplayEntity;
import me.stella.eidos.runtime.entity.VirtualEntityType;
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
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Stress tests and connection-quality benchmarks validating bundle coalescing,
 * backpressure cosmetic shedding, bounded chunk pacing, and KeepAlive drain latency.
 */
class PacketConnectionStressBenchmarkTest {

    private FakeSyncDispatcher sync;
    private ResilientExecutionEngine engine;
    private FakePlatformBridge bridge;
    private PlayerSpatialIndex spatialIndex;

    @BeforeEach
    void setUp() {
        sync = new FakeSyncDispatcher();
        engine = new ResilientExecutionEngine(Logger.getLogger("ConnStress"), sync, 4);
        bridge = new FakePlatformBridge();
        spatialIndex = new PlayerSpatialIndex(bridge, engine, Logger.getLogger("ConnStress"));
    }

    @AfterEach
    void tearDown() {
        spatialIndex.shutdown();
        engine.close();
        sync.close();
    }

    @Test
    void soundStormCoalescingReducesFlushesToOnePerViewer() {
        UUID world = UUID.randomUUID();
        Map<UUID, PlayerSnapshot> map = seedPlayers(world, 200);
        spatialIndex.setSnapshot(map);

        ConnectionTrafficShaper shaper = new ConnectionTrafficShaper(bridge, TrafficShaperConfig.defaults());
        AtomicLong clock = new AtomicLong(50_000L);
        PacketSoundDispatcher sounds = new PacketSoundDispatcher(
                bridge, spatialIndex, engine, shaper, Logger.getLogger("ConnStress"),
                ExecutionMode.VIRTUAL, 500, clock::get, false
        );

        // 20 distinct sounds * 200 viewers = 4,000 logical deliveries
        for (int i = 0; i < 20; i++) {
            sounds.dispense(world, i * 1.5, 64.0, 0.0,
                    SoundRequest.ofKey("custom:storm_" + i, 1.0f, 1.0f).withCategory(SoundCategory.PLAYERS).withPriority(SoundPriority.IMPORTANT),
                    128.0);
        }
        sounds.flushNow();

        // Coalesced into 1 bundle send per viewer (200 sends instead of 4,000), and coalesced once across 200 viewers
        assertEquals(200L, shaper.deliveredChunks());
        assertEquals(1L, bridge.coalesceCalls());
        assertEquals(4_000L, sounds.dispatchedPackets());
        sounds.shutdown();
    }

    @Test
    void framedMovingEntitiesAndParticlesCoalesceIntoSingleFramePerViewer() throws Exception {
        UUID world = UUID.randomUUID();
        List<UUID> viewers = new ArrayList<>(200);
        Map<UUID, PlayerSnapshot> map = new HashMap<>(400);
        for (int i = 0; i < 200; i++) {
            UUID id = UUID.randomUUID();
            viewers.add(id);
            map.put(id, new PlayerSnapshot(id, world, 0, 64, 0, bridge.createHandle(id)));
        }
        spatialIndex.setSnapshot(map);

        ConnectionTrafficShaper shaper = new ConnectionTrafficShaper(bridge, TrafficShaperConfig.defaults());
        PacketFrameCoordinator frames = new PacketFrameCoordinator(
                bridge, engine, spatialIndex, shaper, Logger.getLogger("ConnStress")
        );
        VirtualEntityManager entities = new VirtualEntityManager(
                bridge, engine, spatialIndex, frames, new ClientProtocolGate(), 60, ExecutionMode.VIRTUAL
        );
        PacketParticleDispatcher particles = new PacketParticleDispatcher(
                bridge, spatialIndex, engine, frames, shaper, ExecutionMode.VIRTUAL
        );

        // Spawn 50 stands for 200 viewers first
        List<VirtualArmorStandEntity> stands = new ArrayList<>(50);
        for (int i = 0; i < 50; i++) {
            VirtualArmorStandEntity stand = entities.createArmorStand(ScopeId.RUNTIME, 
                    EntityPosition.of(world, i * 0.5, 64, 0), ArmorStandState.DEFAULT
            );
            for (UUID viewer : viewers) {
                stand.addViewer(viewer);
            }
            stands.add(stand);
        }
        awaitCondition(() -> stands.stream().allMatch(st -> st.renderedViewers().size() == 200), 5000);
        awaitCondition(() -> bridge.packetsFor(viewers.get(199)).size() >= 1, 3000);
        Thread.sleep(300);
        bridge.clearDeliveries();
        long coalesceBefore = bridge.coalesceCalls();

        // Now move all 50 stands + emit 10 particles inside ONE PacketFrame
        CompletableFuture<Integer> particleFuture;
        try (PacketFrame ignored = frames.openFrame()) {
            for (int i = 0; i < stands.size(); i++) {
                stands.get(i).setPositionFast(EntityPosition.of(world, i * 0.5, 64.5, 0.25));
            }
            List<ParticleRequest> burst = new ArrayList<>(10);
            for (int p = 0; p < 10; p++) {
                burst.add(ParticleRequest.of(Particle.FLAME, 1, 0, 0, 0, 0.01f));
            }
            particleFuture = particles.deliverBatch(world, 0, 64, 0, burst, 32.0);
        }

        assertEquals(200, particleFuture.get(3, TimeUnit.SECONDS));
        awaitCondition(() -> bridge.packetsFor(viewers.get(199)).size() >= 1, 3000);

        // Each viewer receives 1 coalesced bundle containing all 50 moves + 10 particles (60 packets)
        assertEquals(1, bridge.packetsFor(viewers.get(0)).size());
        assertEquals(60, bridge.flattenedPacketsFor(viewers.get(0)).size());
        // Coalesced once for all 200 identical viewers!
        assertEquals(1L, bridge.coalesceCalls() - coalesceBefore);

        particles.shutdown();
        entities.despawnAll();
        frames.clearAllPipelines();
    }

    @Test
    void congestedConnectionsShedCosmeticsWhilePreservingCriticalLifecycle() throws Exception {
        UUID world = UUID.randomUUID();
        List<UUID> healthy = new ArrayList<>(90);
        List<UUID> congested = new ArrayList<>(10);
        Map<UUID, PlayerSnapshot> map = new HashMap<>(200);

        for (int i = 0; i < 100; i++) {
            UUID id = UUID.randomUUID();
            Object handle = bridge.createHandle(id);
            if (i < 10) {
                bridge.setWritable(id, false); // Simulate saturated TCP send buffer
                congested.add(id);
            } else {
                healthy.add(id);
            }
            map.put(id, new PlayerSnapshot(id, world, 0, 64, 0, handle));
        }
        spatialIndex.setSnapshot(map);

        ConnectionTrafficShaper shaper = new ConnectionTrafficShaper(bridge, TrafficShaperConfig.defaults());
        PacketFrameCoordinator frames = new PacketFrameCoordinator(
                bridge, engine, spatialIndex, shaper, Logger.getLogger("ConnStress")
        );
        PacketParticleDispatcher particles = new PacketParticleDispatcher(
                bridge, spatialIndex, engine, frames, shaper, ExecutionMode.VIRTUAL
        );
        List<UUID> all = new ArrayList<>(100);
        all.addAll(congested);
        all.addAll(healthy);

        // Dispatch a frame mixing CRITICAL entity spawn + COSMETIC particle burst
        try (PacketFrame ignored = frames.openFrame()) {
            frames.addOrdered(all, PacketPriority.CRITICAL, () -> List.of(
                    new FakePlatformBridge.PacketRecord("SPAWN_AS", 777, "boss")
            ));
            particles.deliverBatch(world, 0, 64, 0, List.of(
                    ParticleRequest.of(Particle.FLAME, 5, 0, 0, 0, 0.01f),
                    ParticleRequest.of(Particle.SMOKE, 5, 0, 0, 0, 0.01f)
            ), 32.0);
        }

        awaitCondition(() -> bridge.packetsFor(healthy.get(89)).size() >= 1
                && bridge.packetsFor(congested.get(9)).size() >= 1, 3000);

        // Congested players shed cosmetic particles but STILL received the CRITICAL spawn
        assertTrue(shaper.shedBackpressurePackets() >= 20L);
        for (UUID bad : congested) {
            List<FakePlatformBridge.PacketRecord> recs = bridge.flattenedPacketsFor(bad);
            assertEquals(1, recs.size());
            assertEquals("SPAWN_AS", recs.get(0).kind());
        }
        // Healthy players received both CRITICAL spawn + COSMETIC particles
        for (UUID good : healthy) {
            List<FakePlatformBridge.PacketRecord> recs = bridge.flattenedPacketsFor(good);
            assertEquals(3, recs.size());
        }

        particles.shutdown();
        frames.clearAllPipelines();
    }

    /**
     * The shaper paces a mega payload on its own (virtual) thread and never on a Netty event loop, so a
     * keep-alive queued on the viewer's loop waits at most for the chunks released in the current burst. The
     * event loop is modelled on a logical clock (1 ms of loop work per sent chunk, drained by each pacing pause),
     * which makes the bound independent of machine load.
     */
    @Test
    void megaPayloadChunkPacingPreservesOrderAndKeepsKeepAliveLatencyBounded() throws Exception {
        List<Object> megaPayload = new ArrayList<>(1200);
        for (int i = 0; i < 1200; i++) {
            megaPayload.add(new FakePlatformBridge.PacketRecord("PART", i, "payload"));
        }
        long burstChunks = 2;

        // paced: keep-alive backlog never exceeds the chunks of one burst
        PacedRun paced = runPaced(megaPayload, 10L, (int) burstChunks);
        assertEquals(1200, paced.delivered.size());
        for (int i = 0; i < 1200; i++) {
            assertEquals(i, paced.delivered.get(i).entityId());
        }
        assertTrue(paced.shaper.pacedChunks() >= 8L);
        assertTrue(paced.maxKeepAliveWaitMillis <= burstChunks,
                "keep-alive waits behind " + paced.maxKeepAliveWaitMillis + " ms of chunk work");

        // unpaced control: the same payload released at once makes a keep-alive wait for every chunk
        PacedRun unpaced = runPaced(megaPayload, 0L, (int) burstChunks);
        assertEquals(1200, unpaced.delivered.size());
        assertEquals(10L, unpaced.maxKeepAliveWaitMillis, "control: all 10 chunks queue ahead of the keep-alive");
    }

    private record PacedRun(ConnectionTrafficShaper shaper,
                            List<FakePlatformBridge.PacketRecord> delivered,
                            long maxKeepAliveWaitMillis) {
    }

    private PacedRun runPaced(List<Object> megaPayload, long pacingDelayMillis, int burstChunks) {
        TrafficShaperConfig config = TrafficShaperConfig.builder()
                .maxBundlePackets(128)
                .maxBytesPerViewerPerTick(12_288)
                .maxChunksPerViewerPerTick(burstChunks)
                .pacingDelayMillis(pacingDelayMillis)
                .build();
        UUID viewer = UUID.randomUUID();
        Object handle = bridge.createHandle(viewer);
        // Logical event loop: one millisecond of encode work per chunk sent, drained as logical time passes.
        long[] backlogMillis = {0L};
        long[] logicalNow = {0L};
        int[] observed = {0};
        long[] maxWait = {0L};
        Runnable observe = () -> {
            int total = bridge.deliveries().size();
            backlogMillis[0] += total - observed[0];
            observed[0] = total;
            maxWait[0] = Math.max(maxWait[0], backlogMillis[0]); // a keep-alive queued now waits for the backlog
        };
        ConnectionTrafficShaper shaper = new ConnectionTrafficShaper(bridge, config, SwiftNetworkProfile.DEFAULT,
                () -> logicalNow[0], millis -> {
            observe.run();
            logicalNow[0] += millis;
            backlogMillis[0] = Math.max(0L, backlogMillis[0] - millis);
        });
        bridge.clearDeliveries();
        List<Object> chunks = bridge.coalesceBounded(megaPayload, config.maxBundlePackets());
        assertEquals(10, chunks.size()); // ceil(1200 / 128) = 10 bounded chunks
        shaper.deliverPreCoalesced(viewer, handle, chunks, PacketPriority.NORMAL);
        observe.run();
        return new PacedRun(shaper, bridge.flattenedPacketsFor(viewer), maxWait[0]);
    }

    @Test
    void targetedParticlesCoalesceOncePerWorld() throws Exception {
        UUID worldA = UUID.randomUUID();
        UUID worldB = UUID.randomUUID();
        List<UUID> viewers = new ArrayList<>(200);
        Map<UUID, PlayerSnapshot> map = new HashMap<>(400);
        for (int i = 0; i < 200; i++) {
            UUID id = UUID.randomUUID();
            viewers.add(id);
            UUID world = (i % 2 == 0) ? worldA : worldB;
            map.put(id, new PlayerSnapshot(id, world, 0, 64, 0, bridge.createHandle(id)));
        }
        spatialIndex.setSnapshot(map);

        TrafficShaperConfig config = TrafficShaperConfig.builder()
                .maxCosmeticPacketsPerViewerPerTick(50)
                .build();
        ConnectionTrafficShaper shaper = new ConnectionTrafficShaper(bridge, config);
        PacketFrameCoordinator frames = new PacketFrameCoordinator(
                bridge, engine, spatialIndex, shaper, Logger.getLogger("ConnStress")
        );
        PacketParticleDispatcher particles = new PacketParticleDispatcher(
                bridge, spatialIndex, engine, frames, shaper, ExecutionMode.VIRTUAL
        );

        List<PositionedParticle> batch = new ArrayList<>(40);
        for (int i = 0; i < 20; i++) {
            batch.add(new PositionedParticle(worldA, i, 64, 0, ParticleRequest.of(Particle.END_ROD, 1, 0, 0, 0, 0)));
            batch.add(new PositionedParticle(worldB, i, 64, 0, ParticleRequest.of(Particle.FLAME, 1, 0, 0, 0, 0)));
        }

        int reached = particles.dispenseTo(viewers, batch).get(3, TimeUnit.SECONDS);
        assertEquals(200, reached);
        // Coalesced once per world (2 calls total), NOT 200 times per viewer!
        assertEquals(2L, bridge.coalesceCalls());

        particles.shutdown();
        frames.clearAllPipelines();
    }

    @Test
    void swiftProfileCalibratesThresholdsAndViewerBackpressureTransitions() {
        SwiftNetworkProfile defaultProfile = SwiftNetworkProfile.DEFAULT;
        assertFalse(defaultProfile.swiftDetected());
        assertEquals(65_536L, defaultProfile.yellowMarkBytes());
        assertEquals(524_288L, defaultProfile.redMarkBytes());
        assertEquals(2_097_152L, defaultProfile.criticalMarkBytes());

        SwiftNetworkProfile swiftProfile = new SwiftNetworkProfile(true, true, 32_768, 2_097_152L);
        assertTrue(swiftProfile.swiftDetected());
        assertEquals(32_768L, swiftProfile.yellowMarkBytes());
        assertEquals(262_144L, swiftProfile.redMarkBytes());
        assertEquals(524_288L, swiftProfile.criticalMarkBytes());

        ViewerBackpressure backpressure = new ViewerBackpressure(bridge, swiftProfile);
        UUID viewer = UUID.randomUUID();
        Object handle = bridge.createHandle(viewer);

        assertEquals(ViewerBackpressure.CongestionLevel.GREEN, backpressure.levelForHandle(handle));

        bridge.setPendingOutboundBytes(viewer, 40_000L);
        assertEquals(ViewerBackpressure.CongestionLevel.YELLOW, backpressure.levelForHandle(handle));

        bridge.setPendingOutboundBytes(viewer, 300_000L);
        assertEquals(ViewerBackpressure.CongestionLevel.RED, backpressure.levelForHandle(handle));
        assertEquals(4, backpressure.recommendedInterpolationTicks(ViewerBackpressure.CongestionLevel.RED, 2));

        int redRendered = 0;
        for (long seq = 0; seq < 16; seq++) {
            if (backpressure.shouldRenderUpdate(ViewerBackpressure.CongestionLevel.RED, seq)) {
                redRendered++;
            }
        }
        assertEquals(4, redRendered);
        assertEquals(12L, backpressure.redDecimated());

        bridge.setPendingOutboundBytes(viewer, 600_000L);
        assertEquals(ViewerBackpressure.CongestionLevel.CRITICAL, backpressure.levelForHandle(handle));
        assertEquals(8, backpressure.recommendedInterpolationTicks(ViewerBackpressure.CongestionLevel.CRITICAL, 2));

        int criticalRendered = 0;
        for (long seq = 0; seq < 16; seq++) {
            if (backpressure.shouldRenderUpdate(ViewerBackpressure.CongestionLevel.CRITICAL, seq)) {
                criticalRendered++;
            }
        }
        assertEquals(2, criticalRendered);
        assertEquals(14L, backpressure.criticalDecimated());
    }

    @Test
    void unframedParticleStormCoalescesIntoSingleBundlePerViewerPerTick() throws Exception {
        UUID world = UUID.randomUUID();
        List<UUID> viewers = new ArrayList<>(50);
        Map<UUID, PlayerSnapshot> map = new HashMap<>(100);
        for (int i = 0; i < 50; i++) {
            UUID id = UUID.randomUUID();
            viewers.add(id);
            map.put(id, new PlayerSnapshot(id, world, 0, 64, 0, bridge.createHandle(id)));
        }
        spatialIndex.setSnapshot(map);

        TrafficShaperConfig config = TrafficShaperConfig.builder()
                .maxCosmeticPacketsPerViewerPerTick(64)
                .build();
        ConnectionTrafficShaper shaper = new ConnectionTrafficShaper(bridge, config);
        PacketFrameCoordinator frames = new PacketFrameCoordinator(
                bridge, engine, spatialIndex, shaper, Logger.getLogger("ConnStress")
        );
        PacketParticleDispatcher particles = new PacketParticleDispatcher(
                bridge, spatialIndex, engine, frames, shaper, ExecutionMode.VIRTUAL, false
        );

        List<CompletableFuture<Integer>> futures = new ArrayList<>(40);
        for (int i = 0; i < 40; i++) {
            futures.add(particles.deliverBatch(world, 0, 64, 0, List.of(ParticleRequest.of(Particle.FLAME, 1, 0, 0, 0, 0.01f)), 32.0));
        }

        particles.flushNow();

        for (CompletableFuture<Integer> future : futures) {
            assertEquals(50, future.get(2, TimeUnit.SECONDS));
        }
        assertEquals(1, bridge.packetsFor(viewers.get(0)).size());
        assertEquals(40, bridge.flattenedPacketsFor(viewers.get(0)).size());
        assertEquals(1L, bridge.coalesceCalls());

        particles.shutdown();
        frames.clearAllPipelines();
    }

    @Test
    void congestedDisplayViewerDecimatesAndResyncsCleanly() throws Exception {
        UUID world = UUID.randomUUID();
        UUID viewer = UUID.randomUUID();
        Object handle = bridge.createHandle(viewer);
        spatialIndex.setSnapshot(Map.of(viewer, new PlayerSnapshot(viewer, world, 0, 64, 0, handle)));

        ConnectionTrafficShaper shaper = new ConnectionTrafficShaper(
                bridge, TrafficShaperConfig.builder().decimateEntityUpdates(true).build(), SwiftNetworkProfile.DEFAULT
        );
        PacketFrameCoordinator frames = new PacketFrameCoordinator(
                bridge, engine, spatialIndex, shaper, Logger.getLogger("ConnStress")
        );
        VirtualEntityManager entities = new VirtualEntityManager(
                bridge, engine, spatialIndex, frames, new ClientProtocolGate(), 50, ExecutionMode.VIRTUAL
        );

        VirtualDisplayEntity display = entities.createDisplay(ScopeId.RUNTIME,
                EntityPosition.of(world, 0, 64, 0),
                VirtualDisplayEntity.Content.block(org.bukkit.Material.STONE, null),
                Transform.IDENTITY,
                DisplayAppearance.DEFAULT
        );
        display.addViewer(viewer);
        awaitCondition(() -> display.isRenderedFor(viewer), 2000);
        awaitCondition(() -> bridge.flattenedPacketsFor(viewer).size() >= 1, 2000);
        Thread.sleep(100);
        bridge.clearDeliveries();

        // Simulate CRITICAL congestion (above 2 MiB default mark); 3 updates -> seq 1..6 are all decimated (none % 8 == 0)
        bridge.setPendingOutboundBytes(viewer, 3_000_000L);
        for (int i = 1; i <= 3; i++) {
            try (PacketFrame ignored = frames.openFrame()) {
                display.setPositionFast(EntityPosition.of(world, i * 0.25, 64, 0));
                display.setTransform(Transform.builder().translation(i * 0.1f, 0.0f, 0.0f).interpolationDuration(2).build());
            }
        }
        awaitCondition(() -> shaper.backpressure().criticalDecimated() >= 6L, 2000);
        assertEquals(0, bridge.flattenedPacketsFor(viewer).size());

        // Recover to GREEN and emit final state -> viewer must receive full POS_SYNC + TRANSFORM_DISPLAY resync
        bridge.clearDeliveries();
        bridge.setPendingOutboundBytes(viewer, 0L);
        EntityPosition finalPos = EntityPosition.of(world, 3.5, 65.0, 1.5);
        Transform finalTransform = Transform.builder().translation(1.7f, 0.5f, 0.0f).interpolationDuration(2).build();
        try (PacketFrame ignored = frames.openFrame()) {
            display.setPositionFast(finalPos);
            display.setTransform(finalTransform);
        }
        awaitCondition(() -> bridge.flattenedPacketsFor(viewer).size() >= 2, 2000);

        List<FakePlatformBridge.PacketRecord> resync = bridge.flattenedPacketsFor(viewer);
        assertTrue(resync.stream().anyMatch(p -> "POS_SYNC".equals(p.kind()) && "3.5,65.0,1.5".equals(p.detail())));
        assertTrue(resync.stream().anyMatch(p -> "TRANSFORM_DISPLAY".equals(p.kind())
                && finalTransform.equals(p.detail())));

        entities.handlePlayerQuit(viewer);
        assertTrue(display.renderedViewers().isEmpty());
        entities.despawnAll();
        frames.clearAllPipelines();
    }

    @Test
    void congestedDisplayViewerReceivesEveryUpdateByDefault() throws Exception {
        UUID world = UUID.randomUUID();
        UUID viewer = UUID.randomUUID();
        Object handle = bridge.createHandle(viewer);
        spatialIndex.setSnapshot(Map.of(viewer, new PlayerSnapshot(viewer, world, 0, 64, 0, handle)));

        ConnectionTrafficShaper shaper = new ConnectionTrafficShaper(
                bridge, TrafficShaperConfig.defaults(), SwiftNetworkProfile.DEFAULT
        );
        PacketFrameCoordinator frames = new PacketFrameCoordinator(
                bridge, engine, spatialIndex, shaper, Logger.getLogger("ConnStress")
        );
        VirtualEntityManager entities = new VirtualEntityManager(
                bridge, engine, spatialIndex, frames, new ClientProtocolGate(), 50, ExecutionMode.VIRTUAL
        );

        VirtualDisplayEntity display = entities.createDisplay(ScopeId.RUNTIME,
                EntityPosition.of(world, 0, 64, 0),
                VirtualDisplayEntity.Content.block(org.bukkit.Material.STONE, null),
                Transform.IDENTITY,
                DisplayAppearance.DEFAULT
        );
        display.addViewer(viewer);
        awaitCondition(() -> display.isRenderedFor(viewer), 2000);
        awaitCondition(() -> bridge.flattenedPacketsFor(viewer).size() >= 1, 2000);
        Thread.sleep(100);
        bridge.clearDeliveries();

        bridge.setPendingOutboundBytes(viewer, 3_000_000L);
        for (int i = 1; i <= 3; i++) {
            try (PacketFrame ignored = frames.openFrame()) {
                display.setPositionFast(EntityPosition.of(world, i * 0.25, 64, 0));
                display.setTransform(Transform.builder().translation(i * 0.1f, 0.0f, 0.0f).interpolationDuration(2).build());
            }
        }
        awaitCondition(() -> bridge.flattenedPacketsFor(viewer).stream()
                .filter(p -> "TRANSFORM_DISPLAY".equals(p.kind())).count() >= 3, 2000);
        assertEquals(0L, shaper.backpressure().criticalDecimated());

        entities.despawnAll();
        frames.clearAllPipelines();
    }

    private Map<UUID, PlayerSnapshot> seedPlayers(UUID world, int count) {
        Map<UUID, PlayerSnapshot> map = new HashMap<>(count * 2);
        for (int i = 0; i < count; i++) {
            UUID id = UUID.randomUUID();
            map.put(id, new PlayerSnapshot(id, world, i * 0.25, 64, 0, bridge.createHandle(id)));
        }
        return map;
    }

    private static void awaitCondition(java.util.function.BooleanSupplier condition, long timeoutMs) throws InterruptedException {
        long deadline = System.currentTimeMillis() + timeoutMs;
        while (!condition.getAsBoolean() && System.currentTimeMillis() < deadline) {
            Thread.sleep(10);
        }
        assertTrue(condition.getAsBoolean(), "Condition did not become true within " + timeoutMs + "ms");
    }
}
