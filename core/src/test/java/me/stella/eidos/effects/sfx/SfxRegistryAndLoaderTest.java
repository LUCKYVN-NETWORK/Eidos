package me.stella.eidos.effects.sfx;

import me.stella.eidos.api.ScopeId;
import me.stella.eidos.data.registry.ComponentRegistry;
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
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import java.util.logging.Handler;
import java.util.logging.LogRecord;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.*;

class SfxRegistryAndLoaderTest {

    @TempDir
    Path tempDir;

    private Logger logger;
    private List<String> logMessages;
    private FakeSyncDispatcher sync;
    private ResilientExecutionEngine engine;
    private FakePlatformBridge bridge;
    private PlayerSpatialIndex spatialIndex;
    private PacketFrameCoordinator frames;
    private VirtualEntityManager entities;
    private ComponentRegistry components;
    private SfxRegistry registry;
    private PacketSfxDispatcher dispatcher;
    private PluginScopes scopes;

    @BeforeEach
    void setUp() throws Exception {
        logger = Logger.getLogger("SfxRegistryAndLoaderTest");
        logger.setUseParentHandlers(false);
        logMessages = new CopyOnWriteArrayList<>();
        logger.addHandler(new Handler() {
            @Override
            public void publish(LogRecord record) {
                if (record != null && record.getMessage() != null) {
                    logMessages.add(record.getMessage());
                }
            }

            @Override
            public void flush() {
            }

            @Override
            public void close() {
            }
        });

        sync = new FakeSyncDispatcher();
        engine = new ResilientExecutionEngine(logger, sync, 4);
        bridge = new FakePlatformBridge();
        spatialIndex = new PlayerSpatialIndex(bridge, engine, logger);
        frames = new PacketFrameCoordinator(bridge, engine, spatialIndex, logger);
        entities = new VirtualEntityManager(bridge, engine, spatialIndex, frames, new ClientProtocolGate(), 64, ExecutionMode.VIRTUAL);
        components = new ComponentRegistry();
        registry = new SfxRegistry();

        Path sharedDir = tempDir.resolve("shared_sfx");
        Files.createDirectories(sharedDir);
        copyFixture("tone_440.wav", sharedDir.resolve("tone_440.wav"));
        copyFixture("tone_440.ogg", sharedDir.resolve("tone_440.ogg")); // collision: .wav wins
        copyFixture("tone_440.mp3", sharedDir.resolve("tone_440.mp3"));
        copyFixture("chord_cmaj.wav", sharedDir.resolve("combat/chord.wav"));
        copyFixture("unsupported_opus.ogg", sharedDir.resolve("bad_opus.ogg"));

        ConnectionTrafficShaper shaper = new ConnectionTrafficShaper(bridge, TrafficShaperConfig.defaults());
        dispatcher = new PacketSfxDispatcher(
                bridge, spatialIndex, engine, shaper, logger,
                registry, SfxConfig.defaults(), sharedDir, System::currentTimeMillis, false);
        scopes = new PluginScopes(engine, entities, components, registry, dispatcher, logger, Duration.ofSeconds(2));
    }

    @AfterEach
    void tearDown() {
        scopes.closeAll();
        dispatcher.shutdown();
        entities.despawnAll();
        frames.clearAllPipelines();
        spatialIndex.shutdown();
        engine.close();
        sync.close();
    }

    private static void copyFixture(String resourceName, Path dst) throws IOException {
        Files.createDirectories(dst.getParent());
        try (InputStream in = SfxRegistryAndLoaderTest.class.getResourceAsStream("/sfx/" + resourceName)) {
            assertNotNull(in, "Missing fixture /sfx/" + resourceName);
            Files.write(dst, in.readAllBytes());
        }
    }

    @Test
    void registryTracksOwnershipAndAtomicRuntimeReplacementPreservesPluginEntries() {
        ScopeId pluginA = ScopeId.next("PluginA");
        SfxId pluginSound = SfxId.of("plugina", "custom");
        SfxId sharedOld = SfxId.shared("old");
        SfxId sharedNew = SfxId.shared("new");

        SfxRegistry.LoadToken tokenA = registry.beginLoad(pluginA);
        CompiledSfx compiledA = CompiledSfx.empty(pluginSound, 200, "shaA", 1L, SfxInstrumentPalette.vanillaHybrid());
        assertTrue(registry.publish(tokenA, compiledA));
        registry.endLoad(tokenA);

        registry.replaceRuntimeEntries(Map.of(
                sharedOld, CompiledSfx.empty(sharedOld, 100, "s1", 1L, SfxInstrumentPalette.vanillaHybrid())));
        assertTrue(registry.has(sharedOld));
        assertTrue(registry.has(pluginSound));

        // Stale runtime reload token cancelled by newer beginRuntimeLoad
        SfxRegistry.LoadToken staleRuntime = registry.beginRuntimeLoad();
        SfxRegistry.LoadToken freshRuntime = registry.beginRuntimeLoad();
        assertTrue(staleRuntime.isCancelled());
        assertFalse(freshRuntime.isCancelled());
        assertFalse(registry.replaceRuntimeEntries(staleRuntime, Map.of()));
        assertTrue(registry.replaceRuntimeEntries(freshRuntime, Map.of(
                sharedNew, CompiledSfx.empty(sharedNew, 100, "s2", 1L, SfxInstrumentPalette.vanillaHybrid()))));

        assertFalse(registry.has(sharedOld));
        assertTrue(registry.has(sharedNew));
        assertTrue(registry.has(pluginSound), "Plugin-scoped sequence must survive shared reload");

        assertEquals(1, registry.unregisterOwnedBy(pluginA));
        assertFalse(registry.has(pluginSound));
        assertTrue(registry.has(sharedNew));
    }

    @Test
    void reloadPrefersWavOverOggAndMp3LogsCollisionAndIsolatesFailures() throws Exception {
        SfxLoadReport report = dispatcher.reload().get(10, TimeUnit.SECONDS);
        assertEquals(2, report.loaded());
        assertEquals(1, report.failed());
        assertTrue(report.loadedIds().contains(SfxId.shared("tone_440")));
        assertTrue(report.loadedIds().contains(SfxId.shared("combat/chord")));
        assertTrue(report.failures().containsKey("bad_opus.ogg"));
        assertTrue(dispatcher.has("eidos:tone_440"));
        assertTrue(dispatcher.has("combat/chord"));
        assertTrue(dispatcher.info("eidos:tone_440").isPresent());
        assertTrue(logMessages.stream().anyMatch(m -> m.contains("SFX id collision")));
    }

    @Test
    void scopedLoadAndCloseOnlyUnregistersOwningScope() throws Exception {
        dispatcher.reload().get(10, TimeUnit.SECONDS);

        Path pluginDir = tempDir.resolve("plugin_sfx");
        copyFixture("impact_click.wav", pluginDir.resolve("hit.wav"));
        copyFixture("tone_440.ogg", pluginDir.resolve("ui/open.ogg"));

        PluginScope scopeA = scopes.scope("Alpha");
        PluginScope scopeB = scopes.scope("Beta");

        SfxLoadReport reportA = scopeA.sfx().loadDirectory(pluginDir).get(10, TimeUnit.SECONDS);
        assertEquals(2, reportA.loaded());
        assertEquals(2, scopeA.sfx().count());
        assertTrue(dispatcher.has("alpha:hit"));
        assertTrue(dispatcher.has("alpha:ui/open"));

        SfxId betaId = scopeB.sfx().loadFile(pluginDir.resolve("hit.wav"), "slash").get(10, TimeUnit.SECONDS);
        assertEquals(SfxId.of("beta", "slash"), betaId);
        assertTrue(dispatcher.has(betaId));

        scopeA.close();
        assertEquals(0, scopeA.sfx().count());
        assertFalse(dispatcher.has("alpha:hit"));
        assertFalse(dispatcher.has("alpha:ui/open"));
        assertTrue(dispatcher.has(betaId), "Closing Alpha must not touch Beta");
        assertTrue(dispatcher.has("eidos:tone_440"), "Closing Alpha must not touch shared eidos entries");

        assertTrue(scopeB.sfx().unregister(betaId));
        assertEquals(0, scopeB.sfx().count());
    }
}
