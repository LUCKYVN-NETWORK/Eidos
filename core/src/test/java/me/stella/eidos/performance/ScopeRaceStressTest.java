package me.stella.eidos.performance;

import me.stella.eidos.api.ScopeId;
import me.stella.eidos.data.contract.ComponentKey;
import me.stella.eidos.data.contract.DataComponent;
import me.stella.eidos.data.contract.ThreadPolicy;
import me.stella.eidos.data.registry.ComponentRegistry;
import me.stella.eidos.effects.sfx.SfxConfig;
import me.stella.eidos.effects.sfx.SfxId;
import me.stella.eidos.effects.sfx.SfxRequest;
import me.stella.eidos.effects.sfx.dsp.CompiledSfx;
import me.stella.eidos.effects.sfx.dsp.SfxInstrumentPalette;
import me.stella.eidos.effects.sfx.runtime.PacketSfxDispatcher;
import me.stella.eidos.effects.sfx.runtime.SfxRegistry;
import me.stella.eidos.execution.contract.ExecutionMode;
import me.stella.eidos.execution.engine.ResilientExecutionEngine;
import me.stella.eidos.platform.bridge.ClientProtocolGate;
import me.stella.eidos.platform.lifecycle.PluginScope;
import me.stella.eidos.platform.lifecycle.PluginScopes;
import me.stella.eidos.platform.network.ConnectionTrafficShaper;
import me.stella.eidos.platform.network.PacketFrameCoordinator;
import me.stella.eidos.platform.network.TrafficShaperConfig;
import me.stella.eidos.platform.spatial.PlayerSnapshot;
import me.stella.eidos.platform.spatial.PlayerSpatialIndex;
import me.stella.eidos.runtime.entity.VirtualArmorStandEntity;
import me.stella.eidos.runtime.model.ArmorStandState;
import me.stella.eidos.runtime.model.EntityPosition;
import me.stella.eidos.runtime.tracking.VirtualEntityManager;
import me.stella.eidos.testsupport.FakePlatformBridge;
import me.stella.eidos.testsupport.FakeSyncDispatcher;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Queue;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Creation, adoption and registration racing {@code close()}: nothing may be left owned by a closed scope.
 */
class ScopeRaceStressTest {

    private static final Logger LOG = Logger.getLogger("ScopeRaceStressTest");
    private static final int ITERATIONS = 200;
    private static final int THREADS = 16;

    private record C0() implements DataComponent { public ComponentKey<?> key() { return null; } }
    private record C1() implements DataComponent { public ComponentKey<?> key() { return null; } }
    private record C2() implements DataComponent { public ComponentKey<?> key() { return null; } }
    private record C3() implements DataComponent { public ComponentKey<?> key() { return null; } }
    private record C4() implements DataComponent { public ComponentKey<?> key() { return null; } }
    private record C5() implements DataComponent { public ComponentKey<?> key() { return null; } }
    private record C6() implements DataComponent { public ComponentKey<?> key() { return null; } }
    private record C7() implements DataComponent { public ComponentKey<?> key() { return null; } }

    private final UUID world = UUID.randomUUID();
    @TempDir
    Path tempDir;
    private FakeSyncDispatcher sync;
    private ResilientExecutionEngine engine;
    private FakePlatformBridge bridge;
    private PlayerSpatialIndex spatialIndex;
    private PacketFrameCoordinator frameCoordinator;
    private VirtualEntityManager entities;
    private ComponentRegistry components;
    private SfxRegistry sfxRegistry;
    private PacketSfxDispatcher sfxDispatcher;
    private PluginScopes scopes;
    private ExecutorService pool;

    @BeforeEach
    void setUp() {
        sync = new FakeSyncDispatcher();
        engine = new ResilientExecutionEngine(LOG, sync, 4);
        bridge = new FakePlatformBridge();
        spatialIndex = new PlayerSpatialIndex(bridge, engine, LOG);
        frameCoordinator = new PacketFrameCoordinator(bridge, engine, spatialIndex, LOG);
        entities = new VirtualEntityManager(bridge, engine, spatialIndex, frameCoordinator, new ClientProtocolGate(),
                100, ExecutionMode.VIRTUAL);
        components = new ComponentRegistry();
        sfxRegistry = new SfxRegistry();
        ConnectionTrafficShaper shaper = new ConnectionTrafficShaper(bridge, TrafficShaperConfig.defaults());
        sfxDispatcher = new PacketSfxDispatcher(
                bridge, spatialIndex, engine, shaper, LOG,
                sfxRegistry, SfxConfig.defaults(), null, System::currentTimeMillis, false);
        scopes = new PluginScopes(engine, entities, components, sfxRegistry, sfxDispatcher, LOG, Duration.ofSeconds(2));
        pool = Executors.newFixedThreadPool(THREADS + 1);
    }

    @AfterEach
    void tearDown() {
        pool.shutdownNow();
        scopes.closeAll();
        sfxDispatcher.shutdown();
        entities.despawnAll();
        frameCoordinator.clearAllPipelines();
        spatialIndex.shutdown();
        engine.close();
        sync.close();
    }

    private EntityPosition at(int x) {
        return EntityPosition.of(world, x % 50, 64, 0);
    }

    @Test
    void creationRacingCloseLeavesNoEntityOwnedByTheClosedScope() throws Exception {
        for (int iteration = 0; iteration < ITERATIONS; iteration++) {
            PluginScope scope = scopes.scope("Race");
            Queue<VirtualArmorStandEntity> created = new ConcurrentLinkedQueue<>();
            AtomicInteger refused = new AtomicInteger();
            AtomicBoolean closeIssued = new AtomicBoolean();
            CountDownLatch start = new CountDownLatch(1);
            List<Future<?>> work = new ArrayList<>();
            for (int t = 0; t < THREADS; t++) {
                work.add(pool.submit(() -> {
                    start.await();
                    for (int i = 0; i < 1_000_000 && !closeIssued.get(); i++) {
                        try {
                            created.add(scope.entities().createArmorStand(at(i), ArmorStandState.DEFAULT));
                        } catch (IllegalStateException closed) {
                            refused.incrementAndGet();
                            return null;
                        }
                    }
                    return null;
                }));
            }
            int closeAfter = ThreadLocalRandom.current().nextInt(1, 60);
            work.add(pool.submit(() -> {
                start.await();
                while (created.size() < closeAfter) {
                    Thread.onSpinWait();
                }
                scope.close();
                closeIssued.set(true);
                return null;
            }));
            start.countDown();
            for (Future<?> f : work) {
                f.get(30, TimeUnit.SECONDS);
            }

            assertFalse(scope.isOpen());
            assertEquals(0, entities.activeCount(), "iteration " + iteration + ": nothing registered survives");
            assertEquals(0, scope.entities().count());
            for (VirtualArmorStandEntity entity : created) {
                assertTrue(entity.isDestroyed(), "iteration " + iteration + ": a returned entity is destroyed");
            }
        }
    }

    @Test
    void adoptionRacingCloseLeavesNoEntityOwnedByTheClosedScope() throws Exception {
        for (int iteration = 0; iteration < ITERATIONS; iteration++) {
            PluginScope scope = scopes.scope("Race");
            Queue<VirtualArmorStandEntity> offered = new ConcurrentLinkedQueue<>();
            Queue<VirtualArmorStandEntity> adopted = new ConcurrentLinkedQueue<>();
            AtomicBoolean closeIssued = new AtomicBoolean();
            CountDownLatch start = new CountDownLatch(1);
            List<Future<?>> work = new ArrayList<>();
            for (int t = 0; t < THREADS; t++) {
                work.add(pool.submit(() -> {
                    start.await();
                    for (int i = 0; i < 1_000_000 && !closeIssued.get(); i++) {
                        VirtualArmorStandEntity entity =
                                entities.createArmorStand(ScopeId.RUNTIME, at(i), ArmorStandState.DEFAULT);
                        offered.add(entity);
                        try {
                            adopted.add(scope.entities().adopt(entity));
                        } catch (IllegalStateException refused) {
                            // closed scope: the entity must stay with the runtime
                        }
                    }
                    return null;
                }));
            }
            int closeAfter = ThreadLocalRandom.current().nextInt(1, 40);
            work.add(pool.submit(() -> {
                start.await();
                while (adopted.size() < closeAfter) {
                    Thread.onSpinWait();
                }
                scope.close();
                closeIssued.set(true);
                return null;
            }));
            start.countDown();
            for (Future<?> f : work) {
                f.get(30, TimeUnit.SECONDS);
            }

            for (VirtualArmorStandEntity entity : offered) {
                if (entity.owner() == scope.id()) {
                    assertTrue(entity.isDestroyed(), "iteration " + iteration + ": an entity owned by a closed scope");
                }
            }
            for (VirtualArmorStandEntity entity : adopted) {
                assertTrue(entity.isDestroyed(), "iteration " + iteration + ": an adopted entity is destroyed");
            }
            assertEquals(0, scope.entities().count());
            entities.destroyOwnedBy(ScopeId.RUNTIME);
            assertEquals(0, entities.activeCount());
        }
    }
    @Test
    void transferRacingBothClosesLeavesNoLiveEntity() throws Exception {
        for (int iteration = 0; iteration < ITERATIONS; iteration++) {
            PluginScope source = scopes.scope("Giver");
            PluginScope target = scopes.scope("Taker");
            AtomicBoolean bothClosed = new AtomicBoolean();
            AtomicInteger transferred = new AtomicInteger();
            CountDownLatch start = new CountDownLatch(1);
            List<Future<?>> work = new ArrayList<>();
            for (int t = 0; t < THREADS; t++) {
                work.add(pool.submit(() -> {
                    start.await();
                    for (int i = 0; i < 1_000_000 && !bothClosed.get(); i++) {
                        VirtualArmorStandEntity entity;
                        try {
                            entity = source.entities().createArmorStand(at(i), ArmorStandState.DEFAULT);
                        } catch (IllegalStateException closed) {
                            return null;
                        }
                        try {
                            source.entities().transfer(entity, target);
                            transferred.incrementAndGet();
                        } catch (IllegalStateException refused) {
                            // target closed or entity already destroyed by the source close
                        }
                    }
                    return null;
                }));
            }
            int closeAfter = ThreadLocalRandom.current().nextInt(1, 40);
            boolean targetFirst = ThreadLocalRandom.current().nextBoolean();
            work.add(pool.submit(() -> {
                start.await();
                while (transferred.get() < closeAfter) {
                    Thread.onSpinWait();
                }
                (targetFirst ? target : source).close();
                return null;
            }));
            work.add(pool.submit(() -> {
                start.await();
                while (transferred.get() < closeAfter + 20 && (targetFirst ? target : source).isOpen()) {
                    Thread.onSpinWait();
                }
                (targetFirst ? source : target).close();
                (targetFirst ? target : source).close();
                bothClosed.set(true);
                return null;
            }));
            start.countDown();
            for (Future<?> f : work) {
                f.get(30, TimeUnit.SECONDS);
            }

            assertEquals(0, entities.activeCount(),
                    "iteration " + iteration + ": an entity outlived both scopes it was passed between");
        }
    }

    @Test
    void componentRegistrationRacingCloseLeavesNothingRegistered() throws Exception {
        Class<?>[] types = {C0.class, C1.class, C2.class, C3.class, C4.class, C5.class, C6.class, C7.class};
        for (int iteration = 0; iteration < ITERATIONS; iteration++) {
            PluginScope scope = scopes.scope("Race");
            CountDownLatch start = new CountDownLatch(1);
            AtomicInteger registered = new AtomicInteger();
            List<Future<?>> work = new ArrayList<>();
            for (int t = 0; t < types.length; t++) {
                int index = t;
                work.add(pool.submit(() -> {
                    start.await();
                    try {
                        register(scope, index, types[index]);
                        registered.incrementAndGet();
                    } catch (IllegalStateException closed) {
                        // refused after close; must have left nothing behind
                    }
                    return null;
                }));
            }
            work.add(pool.submit(() -> {
                start.await();
                while (registered.get() < ThreadLocalRandom.current().nextInt(0, 6)) {
                    Thread.onSpinWait();
                }
                scope.close();
                return null;
            }));
            start.countDown();
            for (Future<?> f : work) {
                f.get(30, TimeUnit.SECONDS);
            }
            assertEquals(0, components.size(), "iteration " + iteration + ": nothing stays registered");
        }
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    private void register(PluginScope scope, int index, Class<?> type) {
        scope.register(ComponentKey.of("race:c" + index, (Class) type, ThreadPolicy.values()[0]));
    }

    @Test
    void sfxLoadAndPlaybackRacingCloseLeavesNothingLeaked() throws Exception {
        Path wavFile = tempDir.resolve("race_tone.wav");
        try (InputStream in = ScopeRaceStressTest.class.getResourceAsStream("/sfx/tone_440.wav")) {
            assertNotNull(in);
            Files.write(wavFile, in.readAllBytes());
        }
        UUID viewer = UUID.randomUUID();
        spatialIndex.setSnapshot(Map.of(viewer, new PlayerSnapshot(viewer, world, 0, 64, 0, bridge.createHandle(viewer))));

        SfxId sharedPlay = SfxId.shared("race_shared");
        SfxRegistry.LoadToken rtTok = sfxRegistry.beginLoad(ScopeId.RUNTIME);
        sfxRegistry.publish(rtTok, new CompiledSfx(
                sharedPlay, 200L, 4, -6.0f, "sha-race", CompiledSfx.ANALYZER_VERSION, 1L,
                SfxInstrumentPalette.vanillaHybrid(),
                new int[]{0, 1, 2, 3, 4},
                new byte[]{2, 2, 2, 2},
                new float[]{440f, 440f, 440f, 440f},
                new float[]{1.19f, 1.19f, 1.19f, 1.19f},
                new float[]{0.8f, 0.8f, 0.8f, 0.8f},
                new byte[]{80, 80, 80, 80},
                new float[]{0.4f, 0.4f, 0.4f, 0.4f},
                new long[]{1L, 2L, 3L, 4L}
        ));
        sfxRegistry.endLoad(rtTok);

        for (int iteration = 0; iteration < ITERATIONS; iteration++) {
            PluginScope scope = scopes.scope("SfxRace");
            AtomicBoolean closeIssued = new AtomicBoolean();
            AtomicInteger startedOps = new AtomicInteger();
            Queue<CompletableFuture<?>> inFlightLoads = new ConcurrentLinkedQueue<>();
            CountDownLatch start = new CountDownLatch(1);
            List<Future<?>> work = new ArrayList<>();

            for (int t = 0; t < THREADS; t++) {
                final int tid = t;
                work.add(pool.submit(() -> {
                    start.await();
                    for (int i = 0; i < 64 && !closeIssued.get(); i++) {
                        try {
                            if ((i & 1) == 0) {
                                inFlightLoads.add(scope.sfx().loadFile(wavFile, "clip_" + tid + "_" + i));
                            } else {
                                scope.sfx().dispense(world, 0, 64, 0, SfxRequest.of(sharedPlay), 16.0);
                                scope.sfx().dispenseTo(List.of(viewer), SfxRequest.of(sharedPlay));
                            }
                            startedOps.incrementAndGet();
                        } catch (IllegalStateException closed) {
                            return null;
                        }
                    }
                    return null;
                }));
            }

            int closeAfter = ThreadLocalRandom.current().nextInt(1, 20);
            work.add(pool.submit(() -> {
                start.await();
                while (startedOps.get() < closeAfter) {
                    Thread.onSpinWait();
                }
                scope.close();
                closeIssued.set(true);
                return null;
            }));

            start.countDown();
            for (Future<?> f : work) {
                f.get(30, TimeUnit.SECONDS);
            }
            for (CompletableFuture<?> cf : inFlightLoads) {
                try {
                    cf.get(10, TimeUnit.SECONDS);
                } catch (Exception ignored) {
                }
            }

            assertFalse(scope.isOpen());
            assertEquals(0, scope.sfx().count(), "iteration " + iteration + ": scoped SFX entry leaked");
            assertEquals(0, sfxRegistry.countOwnedBy(scope.id()), "iteration " + iteration + ": registry entry leaked");
            assertEquals(0, sfxRegistry.inFlightCount(scope.id()), "iteration " + iteration + ": load token leaked");
            assertEquals(0, sfxDispatcher.activePlaybacks(), "iteration " + iteration + ": active playback leaked");
        }
        sfxRegistry.unregister(sharedPlay, ScopeId.RUNTIME);
    }

    @Test
    void sfxLoadNewNeverLeaksEntriesOrTokensAcrossClose() throws Exception {
        Path sfxDir = tempDir.resolve("race_load_new");
        Files.createDirectories(sfxDir);
        try (InputStream in = ScopeRaceStressTest.class.getResourceAsStream("/sfx/impact_click.wav")) {
            assertNotNull(in);
            byte[] wav = in.readAllBytes();
            for (int i = 0; i < 4; i++) {
                Files.write(sfxDir.resolve("clip_" + i + ".wav"), wav);
            }
        }

        for (int iteration = 0; iteration < ITERATIONS; iteration++) {
            PluginScope scope = scopes.scope("SfxLoadNewRace");
            AtomicBoolean closeIssued = new AtomicBoolean();
            AtomicInteger startedOps = new AtomicInteger();
            Queue<CompletableFuture<?>> inFlightLoads = new ConcurrentLinkedQueue<>();
            CountDownLatch start = new CountDownLatch(1);
            List<Future<?>> work = new ArrayList<>();

            for (int t = 0; t < THREADS; t++) {
                work.add(pool.submit(() -> {
                    start.await();
                    for (int i = 0; i < 16 && !closeIssued.get(); i++) {
                        try {
                            inFlightLoads.add(scope.sfx().loadNew(sfxDir));
                            startedOps.incrementAndGet();
                        } catch (IllegalStateException closed) {
                            return null;
                        }
                    }
                    return null;
                }));
            }

            int closeAfter = ThreadLocalRandom.current().nextInt(1, 10);
            work.add(pool.submit(() -> {
                start.await();
                while (startedOps.get() < closeAfter) {
                    Thread.onSpinWait();
                }
                scope.close();
                closeIssued.set(true);
                return null;
            }));

            start.countDown();
            for (Future<?> f : work) {
                f.get(30, TimeUnit.SECONDS);
            }
            for (CompletableFuture<?> cf : inFlightLoads) {
                try {
                    cf.get(10, TimeUnit.SECONDS);
                } catch (Exception ignored) {
                }
            }

            assertFalse(scope.isOpen());
            assertEquals(0, scope.sfx().count(), "iteration " + iteration + ": scoped SFX entry leaked");
            assertEquals(0, sfxRegistry.countOwnedBy(scope.id()), "iteration " + iteration + ": registry entry leaked");
            assertEquals(0, sfxRegistry.inFlightCount(scope.id()), "iteration " + iteration + ": load token leaked");
        }
    }
}
