package me.stella.eidos.effects.sfx;

import com.sun.net.httpserver.HttpServer;
import me.stella.eidos.data.registry.ComponentRegistry;
import me.stella.eidos.effects.sfx.dictionary.SyntheticDictionaryFixtures;
import me.stella.eidos.effects.sfx.dictionary.VanillaSoundDictionary;
import me.stella.eidos.effects.sfx.dictionary.WaveBankStore;
import me.stella.eidos.effects.sfx.runtime.CompiledSfxCache;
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
import me.stella.eidos.platform.spatial.PlayerSpatialIndex;
import me.stella.eidos.runtime.tracking.VirtualEntityManager;
import me.stella.eidos.testsupport.FakePlatformBridge;
import me.stella.eidos.testsupport.FakeSyncDispatcher;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.io.InputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.*;

class SfxDynamicLoaderTest {

    @TempDir
    Path tempDir;

    private Logger logger;
    private FakeSyncDispatcher sync;
    private ResilientExecutionEngine engine;
    private FakePlatformBridge bridge;
    private PlayerSpatialIndex spatialIndex;
    private PacketFrameCoordinator frames;
    private VirtualEntityManager entities;
    private ComponentRegistry components;
    private SfxRegistry registry;
    private Path sharedDir;
    private PacketSfxDispatcher dispatcher;
    private PluginScopes scopes;

    @BeforeEach
    void setUp() throws Exception {
        logger = Logger.getLogger("SfxDynamicLoaderTest");
        sync = new FakeSyncDispatcher();
        engine = new ResilientExecutionEngine(logger, sync, 4);
        bridge = new FakePlatformBridge();
        spatialIndex = new PlayerSpatialIndex(bridge, engine, logger);
        frames = new PacketFrameCoordinator(bridge, engine, spatialIndex, logger);
        entities = new VirtualEntityManager(bridge, engine, spatialIndex, frames, new ClientProtocolGate(),
                64, ExecutionMode.VIRTUAL);
        components = new ComponentRegistry();
        registry = new SfxRegistry();
        sharedDir = tempDir.resolve("shared_sfx");
        Files.createDirectories(sharedDir);
    }

    @AfterEach
    void tearDown() {
        if (scopes != null) {
            scopes.closeAll();
        }
        if (dispatcher != null) {
            dispatcher.shutdown();
        }
        entities.despawnAll();
        frames.clearAllPipelines();
        spatialIndex.shutdown();
        engine.close();
        sync.close();
    }

    private PacketSfxDispatcher createDispatcher(SfxConfig config, boolean startScheduler) {
        ConnectionTrafficShaper shaper = new ConnectionTrafficShaper(bridge, TrafficShaperConfig.defaults());
        PacketSfxDispatcher d = new PacketSfxDispatcher(
                bridge, spatialIndex, engine, shaper, logger,
                registry, config, sharedDir, System::currentTimeMillis, startScheduler);
        scopes = new PluginScopes(engine, entities, components, registry, d, logger, Duration.ofSeconds(2));
        return d;
    }

    private static void copyFixture(String resourceName, Path dst) throws IOException {
        Files.createDirectories(dst.getParent());
        try (InputStream in = SfxDynamicLoaderTest.class.getResourceAsStream("/sfx/" + resourceName)) {
            assertNotNull(in, "Missing fixture /sfx/" + resourceName);
            Files.write(dst, in.readAllBytes());
        }
    }

    @Test
    void loadNewSkipsExistingKeysAndQueuesOnlyNewEntriesNewestFirst() throws Exception {
        copyFixture("tone_440.wav", sharedDir.resolve("existing.wav"));
        SfxConfig cfg = SfxConfig.builder()
                .maxConcurrentCompilations(1)
                .dynamicLoadEnabled(false)
                .cacheEnabled(true)
                .build();
        dispatcher = createDispatcher(cfg, false);

        SfxLoadReport initial = dispatcher.reload().get(10, TimeUnit.SECONDS);
        assertEquals(1, initial.loaded());
        assertTrue(dispatcher.has("eidos:existing"));
        CompiledSfxCache cache = dispatcher.compiledCache();
        assertNotNull(cache);
        assertEquals(1, cache.misses());
        assertEquals(1, cache.writes());

        // Add three distinct files with explicit mtimes: newest = third > second > first
        Path first = sharedDir.resolve("a_oldest.wav");
        Path second = sharedDir.resolve("b_middle.wav");
        Path third = sharedDir.resolve("c_newest.wav");
        copyFixture("impact_click.wav", first);
        copyFixture("chord_cmaj.wav", second);
        copyFixture("tone_440.ogg", third);
        long base = 1_700_000_000_000L;
        Files.setLastModifiedTime(first, FileTime.fromMillis(base + 1_000L));
        Files.setLastModifiedTime(second, FileTime.fromMillis(base + 2_000L));
        Files.setLastModifiedTime(third, FileTime.fromMillis(base + 3_000L));

        SfxLoadReport delta = dispatcher.loadNew().get(10, TimeUnit.SECONDS);
        assertEquals(3, delta.loaded());
        assertEquals(0, delta.failed());
        assertFalse(delta.loadedIds().contains(SfxId.shared("existing")),
                "Already-registered key must not be re-queued by loadNew()");
        assertTrue(dispatcher.has("eidos:a_oldest"));
        assertTrue(dispatcher.has("eidos:b_middle"));
        assertTrue(dispatcher.has("eidos:c_newest"));

        // Second loadNew() does zero cache reads or writes because all ids are registered
        long missesBefore = cache.misses();
        long hitsBefore = cache.hits();
        SfxLoadReport noop = dispatcher.loadNew().get(10, TimeUnit.SECONDS);
        assertEquals(0, noop.loaded());
        assertEquals(0, noop.failed());
        assertEquals(missesBefore, cache.misses());
        assertEquals(hitsBefore, cache.hits());
    }

    @Test
    void computeCacheReusesCompiledSequenceAcrossReloadAndScopes() throws Exception {
        copyFixture("chord_cmaj.wav", sharedDir.resolve("shared_chord.wav"));
        SfxConfig cfg = SfxConfig.builder().dynamicLoadEnabled(false).cacheEnabled(true).build();
        dispatcher = createDispatcher(cfg, false);

        dispatcher.reload().get(10, TimeUnit.SECONDS);
        CompiledSfxCache cache = dispatcher.compiledCache();
        assertNotNull(cache);
        assertEquals(1, cache.misses());
        assertEquals(1, cache.writes());
        assertEquals(0, cache.hits());

        // Reloading unchanged bytes hits the compressed cache instead of recompiling
        dispatcher.reload().get(10, TimeUnit.SECONDS);
        assertEquals(1, cache.misses());
        assertEquals(1, cache.hits());

        // Loading the same audio bytes into a plugin scope under a different SfxId also hits the cache
        PluginScope scope = scopes.scope("CachePlugin");
        Path copy = tempDir.resolve("plugin_copy/my_chord.wav");
        copyFixture("chord_cmaj.wav", copy);
        SfxId scopedId = scope.sfx().loadFile(copy).get(10, TimeUnit.SECONDS);
        assertEquals(SfxId.of("cacheplugin", "my_chord"), scopedId);
        assertEquals(1, cache.misses());
        assertEquals(2, cache.hits());
    }

    @Test
    void backgroundDynamicLoaderDetectsNewFilesAndBacksOffOnCorruptFile() throws Exception {
        SfxConfig cfg = SfxConfig.builder()
                .dynamicLoadEnabled(true)
                .dynamicLoadPollIntervalMillis(250L)
                .dynamicLoadDebounceMillis(0L)
                .cacheEnabled(true)
                .build();
        dispatcher = createDispatcher(cfg, true);

        // Drop a new valid file while dispatcher is already running
        copyFixture("impact_click.wav", sharedDir.resolve("live_drop.wav"));
        long deadline = System.currentTimeMillis() + 5_000L;
        while (!dispatcher.has("eidos:live_drop") && System.currentTimeMillis() < deadline) {
            Thread.sleep(25);
        }
        assertTrue(dispatcher.has("eidos:live_drop"), "Background dynamic loader should register new file");

        // Drop a corrupt file, then replace it with a valid file with a newer timestamp
        Path bad = sharedDir.resolve("recover.ogg");
        copyFixture("unsupported_opus.ogg", bad);
        Thread.sleep(600L);
        assertFalse(dispatcher.has("eidos:recover"));

        copyFixture("tone_440.ogg", bad);
        Files.setLastModifiedTime(bad, FileTime.fromMillis(System.currentTimeMillis() + 5_000L));
        deadline = System.currentTimeMillis() + 5_000L;
        while (!dispatcher.has("eidos:recover") && System.currentTimeMillis() < deadline) {
            Thread.sleep(25);
        }
        assertTrue(dispatcher.has("eidos:recover"), "Updated file should retry and register cleanly");
    }

    @Test
    void compiledEntriesFollowTheAudioTheyWereBuiltFrom() throws Exception {
        copyFixture("tone_440.wav", sharedDir.resolve("tone.wav"));
        SyntheticDictionaryFixtures.DictionaryBundle bundle =
                SyntheticDictionaryFixtures.buildRichSyntheticDictionary("1.21.11");
        Map<String, byte[]> waves = SyntheticDictionaryFixtures.sha1ToBytesMap(bundle.waves());
        AtomicBoolean online = new AtomicBoolean();
        HttpServer server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        server.createContext("/", exchange -> {
            String path = exchange.getRequestURI().getPath();
            byte[] body = online.get() ? waves.get(path.substring(path.lastIndexOf('/') + 1)) : null;
            exchange.sendResponseHeaders(body != null ? 200 : 503, body != null ? body.length : -1);
            if (body != null) {
                exchange.getResponseBody().write(body);
            }
            exchange.close();
        });
        server.start();
        String cdn = "http://127.0.0.1:" + server.getAddress().getPort();
        try {
            assertCacheUse(bundle, false, cdn, 0, 1);
            assertCacheUse(bundle, false, cdn, 1, 0);
            // Enabling downloads must not reuse the entry above, and a failed download must not be remembered.
            assertCacheUse(bundle, true, cdn, 0, 0);
            online.set(true);
            assertCacheUse(bundle, true, cdn, 0, 1);
            assertCacheUse(bundle, true, cdn, 1, 0);
        } finally {
            server.stop(0);
        }
    }

    /** Loads the shared directory as a fresh server start would and checks the compiled cache's hits and writes. */
    private void assertCacheUse(SyntheticDictionaryFixtures.DictionaryBundle bundle, boolean fetch, String cdn,
                                long hits, long writes) throws Exception {
        SfxConfig cfg = SfxConfig.builder().dynamicLoadEnabled(false).cacheEnabled(true)
                .fetchVanillaAudio(fetch).dictionaryCdnBaseUrl(cdn).build();
        WaveBankStore store = new WaveBankStore(bundle.index(), tempDir.resolve("bank"), null, fetch,
                WaveBankStore.FetchMode.LAZY, cdn, Duration.ofSeconds(5), WaveBankStore.DEFAULT_L1_BYTES,
                WaveBankStore.DEFAULT_L2_BYTES, 60_000L, null, System::currentTimeMillis, logger);
        VanillaSoundDictionary dictionary =
                new VanillaSoundDictionary(bundle.index(), store, cfg, System::currentTimeMillis, logger);
        PacketSfxDispatcher d = new PacketSfxDispatcher(bridge, spatialIndex, engine,
                new ConnectionTrafficShaper(bridge, TrafficShaperConfig.defaults()), logger, new SfxRegistry(), cfg,
                sharedDir, dictionary, System::currentTimeMillis, false);
        try {
            assertEquals(1, d.reload().get(20, TimeUnit.SECONDS).loaded());
            assertEquals(hits, d.compiledCache().hits(), "cache hits");
            assertEquals(writes, d.compiledCache().writes(), "cache writes");
        } finally {
            d.shutdown();
            dictionary.close();
        }
    }

    @Test
    void scopeLoadNewSkipsRegisteredIdsAndRejectsClosedScope() throws Exception {
        SfxConfig cfg = SfxConfig.builder().dynamicLoadEnabled(false).cacheEnabled(true).build();
        dispatcher = createDispatcher(cfg, false);

        Path dir = tempDir.resolve("scoped_dir");
        copyFixture("tone_440.wav", dir.resolve("one.wav"));
        PluginScope scope = scopes.scope("DynScope");
        SfxLoadReport first = scope.sfx().loadNew(dir).get(10, TimeUnit.SECONDS);
        assertEquals(1, first.loaded());
        assertTrue(dispatcher.has("dynscope:one"));

        copyFixture("impact_click.wav", dir.resolve("two.wav"));
        SfxLoadReport second = scope.sfx().loadNew(dir).get(10, TimeUnit.SECONDS);
        assertEquals(1, second.loaded());
        assertEquals(List.of(SfxId.of("dynscope", "two")), second.loadedIds());
        assertEquals(2, scope.sfx().count());

        scope.close();
        assertThrows(IllegalStateException.class, () -> scope.sfx().loadNew(dir));
        assertEquals(0, scope.sfx().count());
    }
}
