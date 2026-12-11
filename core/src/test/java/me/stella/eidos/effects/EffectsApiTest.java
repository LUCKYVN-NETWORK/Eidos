package me.stella.eidos.effects;

import me.stella.eidos.effects.particle.PacketParticleDispatcher;
import me.stella.eidos.effects.particle.ParticleRequest;
import me.stella.eidos.effects.particle.PositionedParticle;
import me.stella.eidos.effects.sound.PacketSoundDispatcher;
import me.stella.eidos.effects.sound.SoundPriority;
import me.stella.eidos.effects.sound.SoundRequest;
import me.stella.eidos.execution.contract.ExecutionMode;
import me.stella.eidos.execution.engine.ResilientExecutionEngine;
import me.stella.eidos.platform.network.PacketFrameCoordinator;
import me.stella.eidos.platform.network.TrafficShaperConfig;
import me.stella.eidos.platform.network.ConnectionTrafficShaper;
import me.stella.eidos.platform.spatial.PlayerSnapshot;
import me.stella.eidos.platform.spatial.PlayerSpatialIndex;
import me.stella.eidos.runtime.model.EntityPosition;
import me.stella.eidos.testsupport.FakePlatformBridge;
import me.stella.eidos.testsupport.FakeSyncDispatcher;
import org.bukkit.Location;
import org.bukkit.Particle;
import org.bukkit.SoundCategory;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class EffectsApiTest {

    private final UUID world = UUID.randomUUID();
    private FakeSyncDispatcher sync;
    private ResilientExecutionEngine engine;
    private FakePlatformBridge bridge;
    private PlayerSpatialIndex spatialIndex;
    private PacketFrameCoordinator frames;
    private PacketSoundDispatcher sounds;
    private PacketParticleDispatcher particles;

    @BeforeEach
    void setUp() {
        Logger logger = Logger.getLogger("EffectsApiTest");
        sync = new FakeSyncDispatcher();
        engine = new ResilientExecutionEngine(logger, sync, 4);
        bridge = new FakePlatformBridge();
        spatialIndex = new PlayerSpatialIndex(bridge, engine, logger);
        frames = new PacketFrameCoordinator(bridge, engine, spatialIndex, logger);
        ConnectionTrafficShaper shaper = new ConnectionTrafficShaper(bridge, TrafficShaperConfig.defaults());
        sounds = new PacketSoundDispatcher(bridge, spatialIndex, engine, shaper, logger,
                ExecutionMode.VIRTUAL, 100, System::currentTimeMillis, false);
        particles = new PacketParticleDispatcher(bridge, spatialIndex, engine, frames, shaper,
                ExecutionMode.VIRTUAL, false);
    }

    @AfterEach
    void tearDown() {
        sounds.shutdown();
        particles.shutdown();
        frames.clearAllPipelines();
        spatialIndex.shutdown();
        engine.close();
        sync.close();
    }

    private UUID addPlayer(Map<UUID, PlayerSnapshot> snapshot, double x, double y, double z) {
        UUID id = UUID.randomUUID();
        snapshot.put(id, new PlayerSnapshot(id, world, x, y, z, bridge.createHandle(id)));
        return id;
    }

    @Test
    void soundToPlayersPlaysAtEachPlayersOwnPosition() throws Exception {
        Map<UUID, PlayerSnapshot> snapshot = new HashMap<>();
        UUID a = addPlayer(snapshot, 0, 64, 0);
        UUID b = addPlayer(snapshot, 100, 70, 5);
        spatialIndex.setSnapshot(snapshot);

        int sent = sounds.dispenseTo(List.of(a, b), SoundRequest.ofKey("custom:own_position", 1.0f, 1.0f))
                .get(2, TimeUnit.SECONDS);

        assertEquals(2, sent);
        assertEquals(1, bridge.flattenedPacketsFor(a).size());
        assertEquals(1, bridge.flattenedPacketsFor(b).size());
        List<FakePlatformBridge.SoundCall> calls = bridge.soundCalls();
        assertEquals(2, calls.size());
        assertTrue(calls.contains(new FakePlatformBridge.SoundCall("custom:own_position", 0, 64, 0)));
        assertTrue(calls.contains(new FakePlatformBridge.SoundCall("custom:own_position", 100, 70, 5)));
    }

    @Test
    void soundToPlayersWithExplicitPositionUsesThatPositionForEveryone() throws Exception {
        Map<UUID, PlayerSnapshot> snapshot = new HashMap<>();
        UUID a = addPlayer(snapshot, 0, 64, 0);
        UUID b = addPlayer(snapshot, 100, 70, 5);
        spatialIndex.setSnapshot(snapshot);

        int sent = sounds.dispenseTo(List.of(a, b), world, 7, 8, 9,
                SoundRequest.ofKey("custom:fixed", 1.0f, 1.0f)).get(2, TimeUnit.SECONDS);

        assertEquals(2, sent);
        assertEquals(List.of(new FakePlatformBridge.SoundCall("custom:fixed", 7, 8, 9)), bridge.soundCalls());
    }

    @Test
    void particleToPlayersPlaysAtEachPlayersOwnPositionAndSharesIdenticalSpots() throws Exception {
        Map<UUID, PlayerSnapshot> snapshot = new HashMap<>();
        UUID a = addPlayer(snapshot, 0, 64, 0);
        UUID b = addPlayer(snapshot, 100, 64, 0);
        UUID c = addPlayer(snapshot, 100, 64, 0);
        spatialIndex.setSnapshot(snapshot);

        var future = particles.dispenseTo(List.of(a, b, c), ParticleRequest.of(Particle.FLAME, 1));
        particles.flushNow();

        assertEquals(3, future.get(2, TimeUnit.SECONDS));
        List<FakePlatformBridge.ParticleCall> calls = bridge.particleCalls();
        assertEquals(2, calls.size(), "one packet build per distinct position");
        assertTrue(calls.stream().anyMatch(call -> call.x() == 0.0 && call.y() == 64.0));
        assertTrue(calls.stream().anyMatch(call -> call.x() == 100.0 && call.y() == 64.0));
        assertTrue(bridge.coalesceCalls() <= 2, "at most one coalesce per distinct sequence");
        assertEquals(1, bridge.flattenedPacketsFor(a).size());
        assertEquals(1, bridge.flattenedPacketsFor(b).size());
        assertEquals(1, bridge.flattenedPacketsFor(c).size());
    }

    @Test
    void particleRequestsUseVanillaLimiterFlagsUnlessOptedOut() throws Exception {
        ParticleRequest plain = ParticleRequest.of(Particle.FLAME, 3);
        assertFalse(plain.overrideLimiter());
        assertFalse(plain.alwaysShow());
        assertEquals(1.0f, plain.speed());
        assertTrue(plain.forced().overrideLimiter());
        assertFalse(plain.forced().alwaysShow());
        assertTrue(plain.alwaysShown().alwaysShow());
        assertFalse(plain.alwaysShown().overrideLimiter());
        assertFalse(ParticleRequest.of(Particle.FLAME, 1, 0, 0, 0, 0.1f).overrideLimiter());

        Map<UUID, PlayerSnapshot> snapshot = new HashMap<>();
        UUID a = addPlayer(snapshot, 0, 64, 0);
        spatialIndex.setSnapshot(snapshot);

        particles.dispense(world, 0, 64, 0, plain, 32.0);
        particles.dispense(world, 0, 64, 0, plain.forced().alwaysShown(), 32.0);
        particles.flushNow();

        List<FakePlatformBridge.ParticleCall> calls = bridge.particleCalls();
        assertEquals(2, calls.size());
        assertFalse(calls.get(0).overrideLimiter());
        assertFalse(calls.get(0).alwaysShow());
        assertTrue(calls.get(1).overrideLimiter());
        assertTrue(calls.get(1).alwaysShow());
        assertEquals(2, bridge.flattenedPacketsFor(a).size());
    }

    @Test
    void soundRequestWithersReplaceCategoryAndPriority() {
        SoundRequest base = SoundRequest.ofKey("custom:x", 0.5f, 2.0f);
        assertEquals(SoundCategory.MASTER, base.category());
        assertEquals(SoundPriority.IMPORTANT, base.priority());
        SoundRequest changed = base.withCategory(SoundCategory.PLAYERS).withPriority(SoundPriority.CRITICAL);
        assertEquals(SoundCategory.PLAYERS, changed.category());
        assertEquals(SoundPriority.CRITICAL, changed.priority());
        assertEquals(0.5f, changed.volume());
        assertEquals("custom:x", changed.soundKey());
    }

    @Test
    void nullLocationThrowsAndUnloadedWorldIsSkipped() throws Exception {
        SoundRequest sound = SoundRequest.ofKey("custom:x", 1.0f, 1.0f);
        ParticleRequest particle = ParticleRequest.of(Particle.FLAME, 1);
        assertThrows(NullPointerException.class, () -> sounds.dispense((Location) null, sound, 16.0));
        assertThrows(NullPointerException.class, () -> particles.dispense((Location) null, particle, 16.0));
        assertThrows(NullPointerException.class, () -> sounds.dispense(new Location(null, 0, 0, 0), (SoundRequest) null, 16.0));
        assertThrows(NullPointerException.class, () -> sounds.dispenseTo((List<UUID>) null, sound));
        assertThrows(NullPointerException.class, () -> particles.dispenseTo((List<UUID>) null, particle));
        assertThrows(NullPointerException.class, () -> PositionedParticle.at(null, particle));

        Location unloaded = new Location(null, 0, 64, 0);
        sounds.dispense(unloaded, sound, 16.0);
        particles.dispense(unloaded, particle, 16.0);
        particles.dispense(unloaded, Particle.FLAME, 1, 16.0);
        assertEquals(0, sounds.pendingCount());
        assertEquals(0, sounds.dispenseTo(List.of(UUID.randomUUID()), unloaded, sound).get(2, TimeUnit.SECONDS));
        assertNull(PositionedParticle.at(unloaded, particle));
        assertEquals(0, particles.deliverBatch(world, 0, 64, 0, List.of(), 16.0).get(2, TimeUnit.SECONDS));
    }

    @Test
    void nullRecipientsNanRangesClosedEngineAndConvenienceOverloadsAreHandled() throws Exception {
        Map<UUID, PlayerSnapshot> snapshot = new HashMap<>();
        UUID a = addPlayer(snapshot, 0, 64, 0);
        UUID b = addPlayer(snapshot, 1, 64, 0);
        spatialIndex.setSnapshot(snapshot);

        SoundRequest sound = SoundRequest.ofKey("custom:null_safe", 1.0f, 1.0f);
        ParticleRequest particle = ParticleRequest.of(Particle.FLAME, 1);

        // Null recipients in collections are ignored, not thrown
        assertEquals(2, sounds.dispenseTo(Arrays.asList(a, null, b), sound).get(2, TimeUnit.SECONDS));
        assertEquals(2, sounds.dispenseTo(Arrays.asList(a, null, b), world, 0, 64, 0, sound).get(2, TimeUnit.SECONDS));
        assertEquals(0, sounds.dispenseTo(Collections.singletonList(null), sound).get(2, TimeUnit.SECONDS));

        var pFuture = particles.dispenseTo(Arrays.asList(a, null, b), particle);
        particles.flushNow();
        assertEquals(2, pFuture.get(2, TimeUnit.SECONDS));
        assertEquals(0, particles.dispenseTo(Collections.singletonList(null), particle).get(2, TimeUnit.SECONDS));

        // NaN and non-positive ranges queue nothing
        sounds.dispense(world, 0, 64, 0, sound, Double.NaN);
        sounds.dispense(world, 0, 64, 0, sound, 0.0);
        sounds.dispense(world, 0, 64, 0, sound, -5.0);
        assertEquals(0, sounds.pendingCount());
        assertEquals(0, particles.deliverBatch(world, 0, 64, 0, List.of(particle), Double.NaN).get(2, TimeUnit.SECONDS));

        // EntityPosition and single-player overloads
        bridge.clearDeliveries();
        sounds.dispense(EntityPosition.of(world, 0, 64, 0), sound, 16.0);
        assertEquals(1, sounds.pendingCount());
        assertEquals(1, sounds.dispenseTo(a, sound).get(2, TimeUnit.SECONDS));
        particles.dispense(EntityPosition.of(world, 0, 64, 0), particle, 16.0);
        var singleP = particles.dispenseTo(b, particle);
        particles.flushNow();
        assertEquals(1, singleP.get(2, TimeUnit.SECONDS));

        assertThrows(NullPointerException.class, () -> sounds.dispense((EntityPosition) null, sound, 16.0));
        assertThrows(NullPointerException.class, () -> sounds.dispenseTo((UUID) null, sound));
        assertThrows(NullPointerException.class, () -> particles.dispense((EntityPosition) null, particle, 16.0));
        assertThrows(NullPointerException.class, () -> particles.dispenseTo((UUID) null, particle));

        // Engine closed while dispatcher still invoked completes with 0, never RejectedExecutionException
        engine.close();
        assertEquals(0, sounds.dispenseTo(List.of(a), sound).get(2, TimeUnit.SECONDS));
        assertEquals(0, sounds.dispenseTo(List.of(a), world, 0, 64, 0, sound).get(2, TimeUnit.SECONDS));
    }
}
