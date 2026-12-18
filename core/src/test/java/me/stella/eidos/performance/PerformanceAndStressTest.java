package me.stella.eidos.performance;

import com.sun.net.httpserver.HttpServer;
import me.stella.eidos.api.ScopeId;
import me.stella.eidos.effects.particle.PacketParticleDispatcher;
import me.stella.eidos.effects.particle.ParticleRequest;
import me.stella.eidos.effects.sfx.SfxConfig;
import me.stella.eidos.effects.sfx.SfxId;
import me.stella.eidos.effects.sfx.SfxRequest;
import me.stella.eidos.effects.sfx.codec.PcmAudio;
import me.stella.eidos.effects.sfx.dictionary.DictionarySfxCompiler;
import me.stella.eidos.effects.sfx.dictionary.SyntheticDictionaryFixtures;
import me.stella.eidos.effects.sfx.dictionary.VanillaSoundDictionary;
import me.stella.eidos.effects.sfx.dictionary.WaveBankStore;
import me.stella.eidos.effects.sfx.dsp.CompiledSfx;
import me.stella.eidos.effects.sfx.dsp.FourierSfxCompiler;
import me.stella.eidos.effects.sfx.dsp.SfxInstrumentPalette;
import me.stella.eidos.effects.sfx.runtime.PacketSfxDispatcher;
import me.stella.eidos.effects.sfx.runtime.SfxRegistry;
import me.stella.eidos.effects.sound.PacketSoundDispatcher;
import me.stella.eidos.effects.sound.SoundPriority;
import me.stella.eidos.effects.sound.SoundRequest;
import me.stella.eidos.execution.contract.ExecutionMode;
import me.stella.eidos.execution.engine.ResilientExecutionEngine;
import me.stella.eidos.execution.primitive.SerialPipeline;
import me.stella.eidos.platform.bridge.ClientProtocolGate;
import me.stella.eidos.platform.network.ConnectionTrafficShaper;
import me.stella.eidos.platform.network.PacketFrame;
import me.stella.eidos.platform.network.PacketFrameCoordinator;
import me.stella.eidos.platform.network.TrafficShaperConfig;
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
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayInputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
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

    @Test
    void fourierSfxCompilerThroughputBenchmark() {
        int sr = 24_000;
        float[] samples = new float[sr];
        for (int i = 0; i < sr; i++) {
            double t = (double) i / sr;
            samples[i] = (float) (0.3d * (Math.sin(2 * Math.PI * 261.63d * t)
                    + Math.sin(2 * Math.PI * 329.63d * t)
                    + Math.sin(2 * Math.PI * 392.00d * t)));
        }
        PcmAudio pcm = new PcmAudio(samples, sr);
        SfxId id = SfxId.shared("bench");
        SfxConfig cfg = SfxConfig.defaults();
        SfxInstrumentPalette palette = SfxInstrumentPalette.vanillaHybrid();

        for (int w = 0; w < 3; w++) {
            FourierSfxCompiler.compile(id, pcm, "bench", cfg, palette, () -> false);
        }
        int iterations = 20;
        long startNanos = System.nanoTime();
        int totalVoices = 0;
        for (int i = 0; i < iterations; i++) {
            CompiledSfx compiled = FourierSfxCompiler.compile(id, pcm, "bench", cfg, palette, () -> false);
            totalVoices += compiled.voiceCount();
        }
        double avgMs = ((System.nanoTime() - startNanos) / 1_000_000.0d) / iterations;
        assertTrue(totalVoices > 0);
        assertTrue(avgMs < 80.0d, "1-second FFT compile exceeded 80 ms budget: " + avgMs + " ms");
    }

    @Test
    void sfxDispatcherTenThousandPlaybackChurnStress() throws Exception {
        UUID world = UUID.randomUUID();
        Map<UUID, PlayerSnapshot> map = new HashMap<>(40);
        List<UUID> viewers = new ArrayList<>(20);
        for (int i = 0; i < 20; i++) {
            UUID id = UUID.randomUUID();
            viewers.add(id);
            map.put(id, new PlayerSnapshot(id, world, i, 64, 0, bridge.createHandle(id)));
        }
        spatialIndex.setSnapshot(map);

        SfxRegistry registry = new SfxRegistry();
        SfxId id = SfxId.shared("churn");
        SfxInstrumentPalette palette = SfxInstrumentPalette.vanillaHybrid();
        SfxRegistry.LoadToken tok = registry.beginLoad(ScopeId.RUNTIME);
        registry.publish(tok, new CompiledSfx(
                id, 150L, 3, -6.0f, "sha-churn", CompiledSfx.ANALYZER_VERSION, 1L, palette,
                new int[]{0, 2, 4, 6},
                new byte[]{2, 4, 2, 4, 2, 4},
                new float[]{440f, 880f, 440f, 880f, 440f, 880f},
                new float[]{1.19f, 1.19f, 1.19f, 1.19f, 1.19f, 1.19f},
                new float[]{0.8f, 0.7f, 0.8f, 0.7f, 0.8f, 0.7f},
                new byte[]{80, 75, 80, 75, 80, 75},
                new float[]{0.4f, 0.4f, 0.4f, 0.4f, 0.4f, 0.4f},
                new long[]{1L, 2L, 3L, 4L, 5L, 6L}
        ));
        registry.endLoad(tok);

        AtomicLong clock = new AtomicLong(50_000L);
        ConnectionTrafficShaper shaper = new ConnectionTrafficShaper(bridge, TrafficShaperConfig.defaults());
        PacketSfxDispatcher dispatcher = new PacketSfxDispatcher(
                bridge, spatialIndex, engine, shaper, Logger.getLogger("PerfTest"),
                registry, SfxConfig.defaults(), null, clock::get, false
        );

        int threads = 16;
        int perThread = 625; // 10,000 total playbacks
        CountDownLatch start = new CountDownLatch(1);
        CountDownLatch done = new CountDownLatch(threads);
        AtomicInteger errors = new AtomicInteger();

        for (int t = 0; t < threads; t++) {
            final int tid = t;
            engine.execute(ExecutionMode.VIRTUAL, () -> {
                try {
                    start.await();
                    for (int i = 0; i < perThread; i++) {
                        SoundPriority prio = (i % 10 == 0) ? SoundPriority.CRITICAL : SoundPriority.AMBIENT;
                        dispatcher.dispense(world, (tid * 2.0) % 10.0, 64.0, (i % 10), SfxRequest.of(id).withPriority(prio), 16.0);
                        if ((i & 127) == 0) {
                            dispatcher.tickNow();
                        }
                    }
                } catch (Throwable ex) {
                    errors.incrementAndGet();
                } finally {
                    done.countDown();
                }
            });
        }

        start.countDown();
        assertTrue(done.await(15, TimeUnit.SECONDS));
        assertEquals(0, errors.get());

        for (int t = 0; t < 4; t++) {
            clock.addAndGet(50L);
            dispatcher.tickNow();
        }
        assertTrue(dispatcher.dispatchedPackets() > 0);
        for (UUID viewer : viewers) {
            dispatcher.forgetPlayer(viewer);
        }
        dispatcher.shutdown();
        assertEquals(0, dispatcher.activePlaybacks());
    }

    @Test
    void sfxDispatcherFiveHundredViewerBundledDedup() {
        UUID world = UUID.randomUUID();
        Map<UUID, PlayerSnapshot> map = new HashMap<>(1024);
        List<UUID> viewers = new ArrayList<>(500);
        for (int i = 0; i < 500; i++) {
            UUID id = UUID.randomUUID();
            viewers.add(id);
            map.put(id, new PlayerSnapshot(id, world, (i % 10) * 0.5, 64, (i / 50) * 0.5, bridge.createHandle(id)));
        }
        spatialIndex.setSnapshot(map);

        SfxRegistry registry = new SfxRegistry();
        SfxId id = SfxId.shared("fanout500");
        SfxInstrumentPalette palette = SfxInstrumentPalette.vanillaHybrid();
        SfxRegistry.LoadToken tok = registry.beginLoad(ScopeId.RUNTIME);
        registry.publish(tok, new CompiledSfx(
                id, 100L, 1, -6.0f, "sha-500", CompiledSfx.ANALYZER_VERSION, 1L, palette,
                new int[]{0, 3},
                new byte[]{2, 4, 5},
                new float[]{440f, 880f, 1320f},
                new float[]{1.19f, 1.19f, 0.89f},
                new float[]{0.8f, 0.7f, 0.6f},
                new byte[]{90, 85, 80},
                new float[]{0.4f, 0.4f, 0.7f},
                new long[]{11L, 22L, 33L}
        ));
        registry.endLoad(tok);

        AtomicLong clock = new AtomicLong(80_000L);
        ConnectionTrafficShaper shaper = new ConnectionTrafficShaper(bridge, TrafficShaperConfig.defaults());
        PacketSfxDispatcher dispatcher = new PacketSfxDispatcher(
                bridge, spatialIndex, engine, shaper, Logger.getLogger("PerfTest"),
                registry, SfxConfig.defaults(), null, clock::get, false
        );

        dispatcher.dispense(world, 2.0, 64.0, 2.0, SfxRequest.of(id), 16.0);
        dispatcher.tickNow();

        assertEquals(3, bridge.soundCalls().size(), "Each voice packet must be built once across 500 viewers");
        assertEquals(1L, bridge.coalesceCalls(), "Single shared coalesceBounded call across 500 viewers");
        assertEquals(1L, dispatcher.dispatchedFrames());
        assertEquals(500L * 3L, dispatcher.dispatchedPackets());
        for (UUID viewer : viewers) {
            assertEquals(1, bridge.packetsFor(viewer).size(), "At most 1 bundle per viewer per tick");
        }
        dispatcher.shutdown();
    }

    @Test
    void dictionarySixteenThreadCompileRacingShutdown(@TempDir Path tempDir) throws Exception {
        SyntheticDictionaryFixtures.DictionaryBundle bundle =
                SyntheticDictionaryFixtures.buildRichSyntheticDictionary("1.21.11");
        int sr = 24_000;
        float[] probe = new float[sr / 4];
        for (int i = 0; i < probe.length; i++) {
            double t = (double) i / sr;
            probe[i] = (float) (0.7d * Math.sin(2.0d * Math.PI * 440.0d * t) * Math.exp(-t / 0.15d));
        }
        PcmAudio pcm = new PcmAudio(probe, sr);

        AtomicLong clock = new AtomicLong(100_000L);
        SfxConfig cfg = SfxConfig.defaults();
        WaveBankStore store = new WaveBankStore(
                bundle.index(),
                tempDir.resolve("race-bank"),
                new ByteArrayInputStream(bundle.eswbBytes()),
                false,
                WaveBankStore.FetchMode.LAZY,
                WaveBankStore.DEFAULT_CDN_BASE_URL,
                WaveBankStore.DEFAULT_L1_BYTES,
                WaveBankStore.DEFAULT_L2_BYTES,
                60_000L,
                engine,
                clock::get,
                Logger.getLogger("PerfTest")
        );
        VanillaSoundDictionary dict = new VanillaSoundDictionary(
                bundle.index(), store, cfg, clock::get, Logger.getLogger("PerfTest"));

        int threads = 16;
        CountDownLatch start = new CountDownLatch(1);
        CountDownLatch firstWaveDecoded = new CountDownLatch(threads / 2);
        CountDownLatch done = new CountDownLatch(threads);
        AtomicInteger uncaught = new AtomicInteger();

        for (int t = 0; t < threads; t++) {
            final int tid = t;
            engine.execute(ExecutionMode.ASYNC, () -> {
                try {
                    start.await();
                    for (int iter = 0; iter < 4; iter++) {
                        // Single-flight wave decode + full compile racing concurrent close()
                        store.getOrDecodeWave(iter % bundle.index().waveCount(), () -> false);
                        if (iter == 0) {
                            firstWaveDecoded.countDown();
                        }
                        CompiledSfx compiled = DictionarySfxCompiler.compile(
                                SfxId.shared("race_" + tid + "_" + iter),
                                pcm,
                                "sha-race-" + tid + "-" + iter,
                                cfg,
                                dict,
                                () -> false
                        );
                        assertNotNull(compiled);
                    }
                } catch (Throwable ex) {
                    uncaught.incrementAndGet();
                } finally {
                    done.countDown();
                }
            });
        }

        start.countDown();
        assertTrue(firstWaveDecoded.await(10, TimeUnit.SECONDS));
        dict.close();
        assertTrue(done.await(15, TimeUnit.SECONDS));
        assertEquals(0, uncaught.get(), "Concurrent compile/decode racing shutdown must throw 0 uncaught exceptions");
        assertEquals(0L, store.l1CacheBytes(), "L1 cache bytes must be 0 after shutdown");
        assertEquals(0L, store.l2CacheBytes(), "L2 cache bytes must be 0 after shutdown");
        assertTrue(store.isClosed());
        Path bankPath = store.bankPath();
        assertNotNull(bankPath);
        assertDoesNotThrow(() -> Files.delete(bankPath), "Bank file must be deletable after concurrent shutdown");
    }

    @Test
    void dictionaryLazyFetchConcurrencyRace(@TempDir Path tempDir) throws Exception {
        SyntheticDictionaryFixtures.DictionaryBundle bundle =
                SyntheticDictionaryFixtures.buildRichSyntheticDictionary("1.21.11");
        Map<String, byte[]> shaToOgg = SyntheticDictionaryFixtures.sha1ToBytesMap(bundle.waves());
        ConcurrentHashMap<String, AtomicInteger> fetchCounts = new ConcurrentHashMap<>();

        HttpServer server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        server.createContext("/", exchange -> {
            String path = exchange.getRequestURI().getPath();
            int slash = path.lastIndexOf('/');
            String sha = slash >= 0 ? path.substring(slash + 1) : path;
            byte[] payload = shaToOgg.get(sha);
            if (payload == null) {
                exchange.sendResponseHeaders(404, -1);
                exchange.close();
                return;
            }
            fetchCounts.computeIfAbsent(sha, ignored -> new AtomicInteger()).incrementAndGet();
            try {
                Thread.sleep(15L);
            } catch (InterruptedException ignored) {
            }
            exchange.sendResponseHeaders(200, payload.length);
            try (OutputStream os = exchange.getResponseBody()) {
                os.write(payload);
            }
        });
        server.start();

        String cdnBase = "http://127.0.0.1:" + server.getAddress().getPort();
        AtomicLong clock = new AtomicLong(200_000L);
        WaveBankStore store = new WaveBankStore(
                bundle.index(),
                tempDir.resolve("lazy-race"),
                null,
                true,
                WaveBankStore.FetchMode.LAZY,
                cdnBase,
                Duration.ofSeconds(3),
                WaveBankStore.DEFAULT_L1_BYTES,
                WaveBankStore.DEFAULT_L2_BYTES,
                60_000L,
                engine,
                clock::get,
                Logger.getLogger("PerfTest")
        );

        try {
            int threads = 16;
            CountDownLatch start = new CountDownLatch(1);
            CountDownLatch done = new CountDownLatch(threads);
            AtomicInteger errors = new AtomicInteger();

            int sr = 24_000;
            float[] probe = new float[sr / 4];
            for (int i = 0; i < probe.length; i++) {
                double t = (double) i / sr;
                probe[i] = (float) (0.7d * Math.sin(2.0d * Math.PI * 660.0d * t) * Math.exp(-t / 0.14d));
            }
            PcmAudio pcm = new PcmAudio(probe, sr);
            SfxConfig cfg = SfxConfig.builder().fetchVanillaAudio(true).dictionaryCdnBaseUrl(cdnBase).build();
            AtomicBoolean cancelled = new AtomicBoolean(false);

            for (int t = 0; t < threads; t++) {
                final int tid = t;
                engine.execute(ExecutionMode.VIRTUAL, () -> {
                    try {
                        start.await();
                        // Contend on wave 0, 1, 2 simultaneously via single-flight fetch & decode + compile
                        assertNotNull(store.getOrDecodeWave(tid % 3, cancelled::get));
                        CompiledSfx compiled = DictionarySfxCompiler.compile(
                                SfxId.shared("lazy_race_" + tid),
                                pcm,
                                "sha-lazy-" + tid,
                                cfg,
                                bundle.index(),
                                store,
                                cancelled::get
                        );
                        assertTrue(compiled.voiceCount() >= 1);
                    } catch (Throwable ex) {
                        errors.incrementAndGet();
                    } finally {
                        done.countDown();
                    }
                });
            }

            start.countDown();
            assertTrue(done.await(20, TimeUnit.SECONDS));
            assertEquals(0, errors.get());
            for (Map.Entry<String, AtomicInteger> e : fetchCounts.entrySet()) {
                assertEquals(1, e.getValue().get(),
                        "Single-flight CDN fetch deduplication failed for SHA-1 " + e.getKey());
            }

            Path bankPath = store.bankPath();
            store.close();
            assertEquals(0L, store.l1CacheBytes());
            assertEquals(0L, store.l2CacheBytes());
            assertNotNull(bankPath);
            assertDoesNotThrow(() -> Files.delete(bankPath));
        } finally {
            store.close();
            server.stop(0);
        }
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
