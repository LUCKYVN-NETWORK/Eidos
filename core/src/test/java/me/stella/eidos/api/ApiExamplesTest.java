package me.stella.eidos.api;

import me.stella.eidos.effects.particle.ParticleRequest;
import me.stella.eidos.effects.sfx.SfxId;
import me.stella.eidos.effects.sfx.SfxRequest;
import me.stella.eidos.effects.sound.SoundPriority;
import me.stella.eidos.effects.sound.SoundRequest;
import me.stella.eidos.execution.contract.EidosExecutor;
import me.stella.eidos.execution.contract.ExecutionMode;
import me.stella.eidos.execution.contract.TaskHandle;
import me.stella.eidos.execution.flow.LaneFlow;
import me.stella.eidos.platform.network.PacketFrame;
import me.stella.eidos.platform.spatial.PlayerSnapshot;
import me.stella.eidos.platform.spatial.PlayerSpatialIndex;
import me.stella.eidos.runtime.entity.VirtualDisplayEntity;
import me.stella.eidos.runtime.model.DisplayAppearance;
import me.stella.eidos.runtime.model.EntityPosition;
import me.stella.eidos.runtime.model.TextAppearance;
import me.stella.eidos.testsupport.FakePlatformBridge;
import me.stella.eidos.testsupport.FakeSyncDispatcher;
import net.kyori.adventure.text.Component;
import org.bukkit.Particle;
import org.bukkit.plugin.Plugin;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.InputStream;
import java.lang.reflect.Proxy;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Compiles and, where it can run offline, runs the examples in the {@code package-info.java} files of the
 * consumer packages. Each example method below holds the same code as its package description; when one changes,
 * change the other.
 */
class ApiExamplesTest {

    private FakeSyncDispatcher sync;
    private FakePlatformBridge bridge;
    private EidosRuntime runtime;
    private final UUID world = UUID.randomUUID();
    private final UUID playerId = UUID.randomUUID();

    @BeforeEach
    void start() {
        sync = new FakeSyncDispatcher();
        bridge = new FakePlatformBridge();
        runtime = EidosRuntime.builder(Logger.getLogger("ApiExamples"), sync, bridge)
                // Long period: without a server every refresh captures no players and would replace the
                // snapshot planted below.
                .config(EidosConfig.builder().spatialSnapshotPeriodMillis(60_000L).build())
                .build();
        PlayerSpatialIndex index = (PlayerSpatialIndex) runtime.players();
        CountDownLatch firstRefresh = new CountDownLatch(1);
        // Chained, not replaced: the runtime's own listener keeps the entity manager in step.
        index.setSnapshotListener(snapshot -> {
            runtime.entityManager().onSnapshotPublished(snapshot);
            firstRefresh.countDown();
        });
        runtime.start();
        // The refresh start() fires would replace the planted snapshot if it captured after it.
        assertTrue(awaitQuietly(firstRefresh), "the first spatial refresh publishes");
        index.setSnapshotListener(runtime.entityManager()::onSnapshotPublished);
        index.setSnapshot(Map.of(
                playerId, new PlayerSnapshot(playerId, world, 10, 64, 10, bridge.createHandle(playerId))));
    }

    private static boolean awaitQuietly(CountDownLatch latch) {
        try {
            return latch.await(5, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        }
    }

    @AfterEach
    void stop() {
        runtime.shutdown();
        sync.close();
    }

    private static Plugin plugin(String name) {
        return (Plugin) Proxy.newProxyInstance(Plugin.class.getClassLoader(), new Class<?>[]{Plugin.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "getName" -> name;
                    case "hashCode" -> System.identityHashCode(proxy);
                    case "equals" -> proxy == args[0];
                    case "toString" -> name;
                    default -> throw new UnsupportedOperationException(method.getName());
                });
    }

    // ------------------------------------------------------------------ api: scope and a label that follows a player

    /** Example of the {@code me.stella.eidos.api} package. */
    static TaskHandle<Void> labelFollowsPlayer(EidosService eidos, Plugin plugin, UUID playerId,
                                               AtomicReference<VirtualDisplayEntity> out) {
        EidosScope scope = eidos.scope(plugin);                       // in onEnable; keep it

        PlayerSnapshot at = eidos.players().point(playerId);
        VirtualDisplayEntity label = scope.entities().createTextDisplay(
                at.toPosition().offset(0, 2.2, 0), Component.text("Hello"));
        label.addViewer(playerId);                                    // now it can be seen

        TaskHandle<Void> follow = scope.executor().scheduleAtFixedRate(
                ExecutionMode.VIRTUAL, Duration.ofMillis(50), Duration.ofMillis(50), () -> {
                    PlayerSnapshot now = eidos.players().point(playerId);
                    if (now != null) {
                        label.setPosition(now.toPosition().offset(0, 2.2, 0));
                    }
                });

        scope.onClose(() -> label.removeViewer(playerId));            // your own cleanup runs here, first
        // Nothing to destroy by hand: closing the scope cancels the task and removes the label.
        out.set(label);
        return follow;
    }

    @Test
    void labelFollowsPlayerAndIsReleasedWithTheScope() throws Exception {
        Plugin plugin = plugin("ExamplePlugin");
        AtomicReference<VirtualDisplayEntity> out = new AtomicReference<>();

        TaskHandle<Void> follow = labelFollowsPlayer(runtime, plugin, playerId, out);
        VirtualDisplayEntity label = out.get();
        assertEquals(1, runtime.scope(plugin).entities().count());

        ((PlayerSpatialIndex) runtime.players()).setSnapshot(Map.of(
                playerId, new PlayerSnapshot(playerId, world, 30, 64, 10, bridge.createHandle(playerId))));
        long deadline = System.currentTimeMillis() + 3000;
        while (label.position().x() != 30 && System.currentTimeMillis() < deadline) {
            Thread.sleep(20);
        }
        assertEquals(30.0, label.position().x());
        assertEquals(66.2, label.position().y(), 1e-9);

        EidosScope scope = runtime.scope(plugin);
        scope.close();
        assertTrue(label.isDestroyed());
        assertTrue(follow.status().isCompletedExceptionally() || follow.status().isCancelled());
        assertThrows(java.util.concurrent.RejectedExecutionException.class,
                () -> scope.executor().execute(ExecutionMode.VIRTUAL, () -> { }));
    }

    @Test
    void scopeAfterItsPluginDisabledIsRefused() {
        Plugin plugin = plugin("DisabledPlugin");
        EidosScope scope = runtime.scope(plugin);
        assertTrue(scope.isOpen());
        scope.close();
        assertFalse(scope.isOpen());
        // A fresh scope is handed out after a manual close of a still-enabled plugin.
        EidosScope again = runtime.scope(plugin);
        assertNotNull(again);
        assertTrue(again.isOpen());
    }

    // ------------------------------------------------------------------ execution.contract: load async, apply on main

    static String loadGreeting(UUID id) {
        return "welcome " + id;
    }

    static final AtomicReference<String> APPLIED = new AtomicReference<>();
    static final AtomicReference<Boolean> APPLIED_ON_MAIN = new AtomicReference<>();

    static void applyOnMainThread(EidosExecutor executor, String greeting) {
        APPLIED_ON_MAIN.set(executor.isMainThread());
        APPLIED.set(greeting);
    }

    /** Example of the {@code me.stella.eidos.execution.contract} package: one hop with switchLane. */
    static CompletableFuture<Void> loadThenApply(EidosScope scope, UUID playerId) {
        EidosExecutor executor = scope.executor();

        CompletableFuture<String> loaded =
                executor.supply(ExecutionMode.VIRTUAL, () -> loadGreeting(playerId));    // off the main thread
        return executor.switchLane(loaded, ExecutionMode.SYNC, greeting -> {             // back on the main thread
            applyOnMainThread(executor, greeting);
            return null;
        });
    }

    /** The same with a prebuilt {@link LaneFlow}, for several hops or hot paths. */
    private static final LaneFlow<UUID, Void> GREET = LaneFlow
            .<UUID>input()
            .thenApply(ExecutionMode.VIRTUAL, id -> loadGreeting(id))
            .thenAccept(ExecutionMode.SYNC, greeting -> APPLIED.set(greeting));

    static TaskHandle<Void> greetWithFlow(EidosScope scope, UUID playerId) {
        return scope.executor().start(GREET, playerId);   // or executor.fire(GREET, playerId) when nobody waits
    }

    @Test
    void asyncLoadThenMainThreadApply() throws Exception {
        EidosScope scope = runtime.scope(plugin("LoaderPlugin"));
        APPLIED.set(null);
        loadThenApply(scope, playerId).get(3, TimeUnit.SECONDS);
        assertEquals("welcome " + playerId, APPLIED.get());
        assertEquals(Boolean.TRUE, APPLIED_ON_MAIN.get());

        APPLIED.set(null);
        greetWithFlow(scope, playerId).status().get(3, TimeUnit.SECONDS);
        assertEquals("welcome " + playerId, APPLIED.get());
    }

    // ------------------------------------------------------------------ platform.network: one frame, entity + particles

    /** Example of the {@code me.stella.eidos.platform.network} package. */
    static void frameGroupsEntityAndParticles(EidosService eidos, VirtualDisplayEntity label, UUID world,
                                              double x, double y, double z) {
        try (PacketFrame frame = eidos.openPacketFrame()) {          // close on this same thread
            label.setPosition(EntityPosition.of(world, x, y + 2.2, z));              // joins the frame
            eidos.particles().dispense(world, x, y, z, ParticleRequest.of(Particle.END_ROD, 5), 16);   // joins too
        }                                                             // one send per viewer happens here

        // Sounds never join a frame: they are merged and flushed every 50 ms on their own.
        eidos.sounds().dispense(world, x, y, z,
                SoundRequest.ofKey("minecraft:block.note_block.pling", 1.0f, 1.0f), 16);
    }

    @Test
    void frameGroupsEntityUpdatesAndParticles() throws Exception {
        EidosScope scope = runtime.scope(plugin("FramePlugin"));
        VirtualDisplayEntity label = scope.entities().createTextDisplay(
                EntityPosition.of(world, 10, 66, 10), TextAppearance.of(Component.text("x")));
        label.addViewer(playerId);
        long deadline = System.currentTimeMillis() + 3000;
        while (!label.renderedViewers().contains(playerId) && System.currentTimeMillis() < deadline) {
            Thread.sleep(20);
        }
        assertTrue(label.renderedViewers().contains(playerId), "the viewer gets the spawn");
        Thread.sleep(150);
        bridge.clearDeliveries();

        frameGroupsEntityAndParticles(runtime, label, world, 10, 64, 10);

        deadline = System.currentTimeMillis() + 3000;
        while (bridge.packetsFor(playerId).isEmpty() && System.currentTimeMillis() < deadline) {
            Thread.sleep(20);
        }
        assertFalse(bridge.packetsFor(playerId).isEmpty());
        assertEquals(1, bridge.particleCalls().size());
    }

    // ------------------------------------------------------------------ runtime.entity: a hologram with options

    /** Example of the {@code me.stella.eidos.runtime.entity} package. */
    static VirtualDisplayEntity hologram(EidosScope scope, UUID world, UUID playerId, double x, double y, double z) {
        EntityPosition pos = EntityPosition.of(world, x, y, z);
        VirtualDisplayEntity hologram =
                scope.entities().createTextDisplay(pos, Component.text("Shop"));
        hologram.setAppearance(DisplayAppearance.builder()
                .billboard(DisplayAppearance.Billboard.CENTER)    // always faces the viewer
                .build());
        hologram.setTeleportDuration(3);                           // the client glides over 3 ticks (150 ms)
        hologram.addViewer(playerId);                              // seen only by viewers you add

        hologram.setPosition(pos.offset(0, 1, 0));                 // sent with the next flush, not right here
        return hologram;
    }

    @Test
    void hologramIsCreatedConfiguredAndMoved() {
        EidosScope scope = runtime.scope(plugin("HoloPlugin"));
        VirtualDisplayEntity hologram = hologram(scope, world, playerId, 1, 64, 1);
        assertEquals(65.0, hologram.position().y());
        assertEquals(DisplayAppearance.Billboard.CENTER, hologram.appearance().billboard());
        assertTrue(hologram.logicalViewers().contains(playerId));
    }

    // ------------------------------------------------------------------ effects: area and player sounds

    /** Example of the {@code me.stella.eidos.effects.sound} package. */
    static CompletableFuture<Integer> sounds(EidosService eidos, UUID world, UUID playerId) {
        SoundRequest pling = SoundRequest.ofKey("minecraft:block.note_block.pling", 1.0f, 1.2f);

        // Everyone within 24 blocks of the point; returns nothing, may be merged or dropped under load.
        eidos.sounds().dispense(world, 10, 64, 10, pling.withPriority(SoundPriority.AMBIENT), 24);

        // Chosen players only, at each player's own position; the future counts the players it was handed to.
        return eidos.sounds().dispenseTo(playerId, pling.withPriority(SoundPriority.CRITICAL));
    }

    @Test
    void soundsReachThePlayer() throws Exception {
        assertEquals(1, sounds(runtime, world, playerId).get(3, TimeUnit.SECONDS));
    }

    /** Example of the {@code me.stella.eidos.effects.particle} package. */
    static CompletableFuture<Integer> particles(EidosService eidos, UUID world, UUID playerId) {
        // Vanilla gameplay particles: not forced, respect the client's particle setting.
        eidos.particles().dispense(world, 10, 65, 10, ParticleRequest.of(Particle.END_ROD, 8, 0.2f, 0.2f, 0.2f, 0.01f), 24);

        // Visible from far away and with minimal particles: opt in explicitly.
        ParticleRequest beacon = ParticleRequest.of(Particle.END_ROD, 1).forced().alwaysShown();
        return eidos.particles().dispenseTo(playerId, beacon);
    }

    @Test
    void particlesReachThePlayer() throws Exception {
        assertEquals(1, particles(runtime, world, playerId).get(3, TimeUnit.SECONDS));
    }

    // ------------------------------------------------------------------ api: ownership transfer between scopes

    /** Example of ownership transfer, in the {@code me.stella.eidos.api} package. */
    static VirtualDisplayEntity handOver(EidosService eidos, Plugin pluginA, Plugin pluginB, UUID world) {
        EidosScope mine = eidos.scope(pluginA);
        EidosScope theirs = eidos.scope(pluginB);

        VirtualDisplayEntity banner = mine.entities().createTextDisplay(
                EntityPosition.of(world, 0, 70, 0), Component.text("Event"));

        mine.entities().transfer(banner, theirs);   // now B owns it: closing A leaves it, closing B destroys it
        return banner;
    }

    @Test
    void transferMovesOwnershipBetweenScopes() {
        Plugin a = plugin("PluginA");
        Plugin b = plugin("PluginB");
        VirtualDisplayEntity banner = handOver(runtime, a, b, world);

        runtime.scope(a).close();
        assertFalse(banner.isDestroyed(), "closing the previous owner leaves it alone");
        assertEquals(1, runtime.scope(b).entities().count());

        runtime.scope(b).close();
        assertTrue(banner.isDestroyed());
    }

    // ------------------------------------------------------------------ effects.sfx: load and play compiled SFX

    /** Example of the {@code me.stella.eidos.effects.sfx} package. */
    static CompletableFuture<Integer> synthesizedSfx(EidosService eidos, Plugin plugin, Path sfxDir,
                                                     UUID world, UUID playerId) {
        EidosScope scope = eidos.scope(plugin);

        // Load audio files asynchronously into this plugin's namespace (auto-unregistered on disable).
        // Call eidos.sfx().loadNew() or scope.sfx().loadNew(sfxDir) to pick up newly added files at runtime.
        return scope.sfx().loadDirectory(sfxDir).thenCompose(report -> {
            SfxId slashId = scope.sfx().id("sword_slash");
            if (eidos.sfx().has(slashId)) {
                SfxRequest slash = SfxRequest.of(slashId)
                        .withVolume(0.9f)
                        .withPriority(SoundPriority.IMPORTANT);
                scope.sfx().dispense(world, 10, 64, 10, slash, 16);
                return scope.sfx().dispenseTo(playerId, slash);
            }
            return CompletableFuture.completedFuture(0);
        });
    }

    @Test
    void synthesizedSfxLoadsAndStartsPlayback() throws Exception {
        Path tmp = Files.createTempDirectory("eidos-sfx-example");
        try {
            try (InputStream in = ApiExamplesTest.class.getResourceAsStream("/sfx/tone_440.wav")) {
                assertNotNull(in);
                Files.write(tmp.resolve("sword_slash.wav"), in.readAllBytes());
            }
            Plugin plugin = plugin("SfxExamplePlugin");
            int started = synthesizedSfx(runtime, plugin, tmp, world, playerId).get(10, TimeUnit.SECONDS);
            assertEquals(1, started);
            assertTrue(runtime.sfx().has("sfxexampleplugin:sword_slash"));
            runtime.scope(plugin).close();
            assertFalse(runtime.sfx().has("sfxexampleplugin:sword_slash"));
        } finally {
            Files.walk(tmp)
                    .sorted(java.util.Comparator.reverseOrder())
                    .forEach(p -> {
                        try { Files.deleteIfExists(p); } catch (Exception ignored) { }
                    });
        }
    }
}
