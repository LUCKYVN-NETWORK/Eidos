package me.stella.eidos.effects;

import me.stella.eidos.effects.particle.PacketParticleDispatcher;
import me.stella.eidos.effects.particle.ParticleRequest;
import me.stella.eidos.effects.sound.PacketSoundDispatcher;
import me.stella.eidos.effects.sound.SoundPriority;
import me.stella.eidos.effects.sound.SoundRequest;
import me.stella.eidos.execution.contract.ExecutionMode;
import me.stella.eidos.execution.engine.ResilientExecutionEngine;
import me.stella.eidos.platform.network.ConnectionTrafficShaper;
import me.stella.eidos.platform.network.PacketFrame;
import me.stella.eidos.platform.network.PacketFrameCoordinator;
import me.stella.eidos.platform.network.SwiftNetworkProfile;
import me.stella.eidos.platform.network.TrafficShaperConfig;
import me.stella.eidos.platform.spatial.PlayerSnapshot;
import me.stella.eidos.platform.spatial.PlayerSpatialIndex;
import me.stella.eidos.testsupport.FakePlatformBridge;
import me.stella.eidos.testsupport.FakeSyncDispatcher;
import org.bukkit.Particle;
import org.bukkit.SoundCategory;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.logging.Handler;
import java.util.logging.LogRecord;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.*;

class EffectsDispatcherTest {

    private FakeSyncDispatcher sync;
    private ResilientExecutionEngine engine;
    private FakePlatformBridge bridge;
    private PlayerSpatialIndex spatialIndex;
    private PacketFrameCoordinator frameCoordinator;
    private AtomicLong clock;
    private PacketSoundDispatcher soundDispatcher;
    private PacketParticleDispatcher particleDispatcher;

    @BeforeEach
    void setUp() {
        sync = new FakeSyncDispatcher();
        engine = new ResilientExecutionEngine(Logger.getLogger("EffectsTest"), sync, 4);
        bridge = new FakePlatformBridge();
        spatialIndex = new PlayerSpatialIndex(bridge, engine, Logger.getLogger("EffectsTest"));
        frameCoordinator = new PacketFrameCoordinator(bridge, engine, spatialIndex, Logger.getLogger("EffectsTest"));
        clock = new AtomicLong(10_000L);
        soundDispatcher = new PacketSoundDispatcher(
                bridge, spatialIndex, engine, Logger.getLogger("EffectsTest"),
                ExecutionMode.VIRTUAL, 5, clock::get, false
        );
        particleDispatcher = new PacketParticleDispatcher(
                bridge, spatialIndex, engine, frameCoordinator, ExecutionMode.VIRTUAL
        );
    }

    @AfterEach
    void tearDown() {
        soundDispatcher.shutdown();
        particleDispatcher.shutdown();
        frameCoordinator.clearAllPipelines();
        spatialIndex.shutdown();
        engine.close();
        sync.close();
    }

    @Test
    void quantizesMergesAndEnforcesCapKeepingCriticalSounds() {
        UUID world = UUID.randomUUID();
        UUID viewer = UUID.randomUUID();
        spatialIndex.setSnapshot(Map.of(viewer, new PlayerSnapshot(viewer, world, 0, 64, 0, bridge.createHandle(viewer))));

        // Two sounds within same 0.5-block quantized cell merge into one
        soundDispatcher.dispense(world, 0.1, 64.0, 0.1, SoundRequest.ofKey("minecraft:block.note_block.pling", 1.0f, 1.0f).withCategory(SoundCategory.MASTER).withPriority(SoundPriority.AMBIENT), 16.0);
        soundDispatcher.dispense(world, 0.2, 64.0, 0.2, SoundRequest.ofKey("minecraft:block.note_block.pling", 1.0f, 1.0f).withCategory(SoundCategory.MASTER).withPriority(SoundPriority.CRITICAL), 32.0);
        assertEquals(1, soundDispatcher.pendingCount());

        // Add 6 more distinct sounds so total = 7 > cap(5); CRITICAL must survive
        for (int i = 1; i <= 6; i++) {
            soundDispatcher.dispense(world, i * 2.0, 64.0, 0.0,
                    SoundRequest.ofKey("custom:ambient_" + i, 1.0f, 1.0f).withCategory(SoundCategory.AMBIENT).withPriority(SoundPriority.AMBIENT), 32.0);
        }
        assertEquals(7, soundDispatcher.pendingCount());

        soundDispatcher.flushNow();
        assertEquals(2L, soundDispatcher.droppedByCap());
        assertEquals(5L, soundDispatcher.dispatchedPackets());
        assertTrue(bridge.flattenedPacketsFor(viewer).stream()
                .anyMatch(p -> "minecraft:block.note_block.pling".equals(p.detail())));
    }

    @Test
    void enforcesCooldownTokenBucketAndCriticalBypass() {
        UUID world = UUID.randomUUID();
        UUID viewer = UUID.randomUUID();
        spatialIndex.setSnapshot(Map.of(viewer, new PlayerSnapshot(viewer, world, 0, 64, 0, bridge.createHandle(viewer))));

        // 25 distinct AMBIENT sounds at t=10_000 -> bucket capacity 20 admits 20, drops 5
        for (int i = 0; i < 25; i++) {
            // Use higher cap for this sub-check via direct flush batches of 5
            soundDispatcher.dispense(world, i * 2.0, 64.0, 0.0,
                    SoundRequest.ofKey("custom:s_" + i, 1.0f, 1.0f).withCategory(SoundCategory.MASTER).withPriority(SoundPriority.AMBIENT), 128.0);
            if ((i + 1) % 5 == 0) {
                soundDispatcher.flushNow();
            }
        }
        assertEquals(20L, soundDispatcher.dispatchedPackets());
        assertEquals(5L, soundDispatcher.droppedByBudget());

        // Cooldown check on same sound at t=10_010 (< 50ms)
        clock.set(10_010L);
        soundDispatcher.dispense(world, 0.0, 64.0, 0.0,
                SoundRequest.ofKey("custom:s_0", 1.0f, 1.0f).withCategory(SoundCategory.MASTER).withPriority(SoundPriority.AMBIENT), 128.0);
        soundDispatcher.flushNow();
        assertEquals(1L, soundDispatcher.droppedByCooldown());

        // CRITICAL bypasses both cooldown and empty bucket
        soundDispatcher.dispense(world, 0.0, 64.0, 0.0,
                SoundRequest.ofKey("custom:s_0", 1.0f, 1.0f).withCategory(SoundCategory.MASTER).withPriority(SoundPriority.CRITICAL), 128.0);
        soundDispatcher.flushNow();
        assertEquals(21L, soundDispatcher.dispatchedPackets());

        // Quit cleanup
        soundDispatcher.forgetPlayer(viewer);
    }

    @Test
    void particleDispatcherRidesInsideOpenPacketFrame() throws Exception {
        UUID world = UUID.randomUUID();
        UUID viewer = UUID.randomUUID();
        spatialIndex.setSnapshot(Map.of(viewer, new PlayerSnapshot(viewer, world, 0, 64, 0, bridge.createHandle(viewer))));

        ParticleRequest valid = ParticleRequest.of(Particle.FLAME, 5, 0, 0, 0, 0.01f);
        ParticleRequest invalid = ParticleRequest.of(Particle.DUST, 1);
        assertTrue(valid.isValid());
        assertFalse(invalid.isValid());

        var future = (java.util.concurrent.CompletableFuture<Integer>) null;
        try (PacketFrame ignored = frameCoordinator.openFrame()) {
            future = particleDispatcher.deliverBatch(world, 0, 64, 0, List.of(valid, invalid), 32.0);
        }
        assertEquals(1, future.get(2, TimeUnit.SECONDS));

        long deadline = System.currentTimeMillis() + 2000;
        while (bridge.packetsFor(viewer).isEmpty() && System.currentTimeMillis() < deadline) {
            Thread.sleep(10);
        }
        List<FakePlatformBridge.PacketRecord> records = bridge.flattenedPacketsFor(viewer);
        assertEquals(1, records.size());
        assertEquals("PARTICLE", records.get(0).kind());
    }

    @Test
    void rateLimitsCapWarningsAndShedsImportantOnRedWhileKeepingCritical() {
        Logger customLogger = Logger.getLogger("SoundWarningTest-" + UUID.randomUUID());
        customLogger.setUseParentHandlers(false);
        List<String> warnings = new ArrayList<>();
        customLogger.addHandler(new Handler() {
            @Override
            public void publish(LogRecord record) {
                if (record != null && record.getMessage() != null) {
                    warnings.add(record.getMessage());
                }
            }

            @Override
            public void flush() {
            }

            @Override
            public void close() {
            }
        });

        ConnectionTrafficShaper shaper = new ConnectionTrafficShaper(
                bridge, TrafficShaperConfig.defaults(), SwiftNetworkProfile.DEFAULT, clock::get
        );
        PacketSoundDispatcher localSounds = new PacketSoundDispatcher(
                bridge, spatialIndex, engine, shaper, customLogger,
                ExecutionMode.VIRTUAL, 2, clock::get, false
        );

        UUID world = UUID.randomUUID();
        UUID viewer = UUID.randomUUID();
        Object handle = bridge.createHandle(viewer);
        spatialIndex.setSnapshot(Map.of(viewer, new PlayerSnapshot(viewer, world, 0, 64, 0, handle)));

        // Three over-cap flushes within 5 seconds must emit only 1 warning
        for (int round = 0; round < 3; round++) {
            for (int i = 0; i < 4; i++) {
                localSounds.dispense(world, i * 2.0, 64, 0,
                        SoundRequest.ofKey("custom:cap_" + round + "_" + i, 1.0f, 1.0f).withCategory(SoundCategory.MASTER).withPriority(SoundPriority.CRITICAL),
                        32.0);
            }
            localSounds.flushNow();
            clock.addAndGet(1_000L);
        }
        assertEquals(1, warnings.size());

        // Advance past 5s cooldown -> next over-cap flush emits warning mentioning suppressed count
        clock.addAndGet(5_000L);
        for (int i = 0; i < 4; i++) {
            localSounds.dispense(world, i * 2.0, 64, 0,
                    SoundRequest.ofKey("custom:cap_after_" + i, 1.0f, 1.0f).withCategory(SoundCategory.MASTER).withPriority(SoundPriority.CRITICAL),
                    32.0);
        }
        localSounds.flushNow();
        assertEquals(2, warnings.size());
        assertTrue(warnings.get(1).contains("suppressed"));

        // Put viewer in RED congestion -> IMPORTANT is shed, CRITICAL survives
        bridge.clearDeliveries();
        bridge.setPendingOutboundBytes(viewer, 600_000L);
        localSounds.dispense(world, 0, 64, 0,
                SoundRequest.ofKey("custom:important_shed", 1.0f, 1.0f).withCategory(SoundCategory.PLAYERS).withPriority(SoundPriority.IMPORTANT),
                32.0);
        localSounds.dispense(world, 1, 64, 0,
                SoundRequest.ofKey("custom:critical_kept", 1.0f, 1.0f).withCategory(SoundCategory.PLAYERS).withPriority(SoundPriority.CRITICAL),
                32.0);
        localSounds.flushNow();

        List<FakePlatformBridge.PacketRecord> recs = bridge.flattenedPacketsFor(viewer);
        assertEquals(1, recs.size());
        assertEquals("custom:critical_kept", recs.get(0).detail());
        localSounds.shutdown();
    }
}
