package me.stella.eidos.platform.lifecycle;

import me.stella.eidos.api.ScopeId;
import io.papermc.paper.event.packet.PlayerChunkLoadEvent;
import io.papermc.paper.event.packet.PlayerChunkUnloadEvent;
import me.stella.eidos.effects.sound.SoundDispatcher;
import me.stella.eidos.execution.contract.ExecutionMode;
import me.stella.eidos.execution.engine.ResilientExecutionEngine;
import me.stella.eidos.platform.bridge.ClientProtocolGate;
import me.stella.eidos.platform.network.PacketFrameCoordinator;
import me.stella.eidos.platform.spatial.PlayerSnapshot;
import me.stella.eidos.platform.spatial.PlayerSpatialIndex;
import me.stella.eidos.runtime.entity.VirtualArmorStandEntity;
import me.stella.eidos.runtime.model.ArmorStandState;
import me.stella.eidos.runtime.model.EntityPosition;
import me.stella.eidos.runtime.tracking.VirtualEntityManager;
import me.stella.eidos.testsupport.FakePlatformBridge;
import me.stella.eidos.testsupport.FakeSyncDispatcher;
import org.bukkit.Chunk;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.entity.Player;
import org.bukkit.event.player.PlayerChangedWorldEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Proxy;
import java.util.HashMap;
import java.util.Set;
import java.util.UUID;
import java.util.function.BooleanSupplier;
import java.util.logging.Level;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

/** Chunk events feed the viewer chunk set; quit, world change and seeding keep it consistent. */
class ChunkTrackingLifecycleTest {

    private final UUID worldId = UUID.randomUUID();
    private final UUID otherWorldId = UUID.randomUUID();
    private final World world = proxyWorld(worldId);
    private final World otherWorld = proxyWorld(otherWorldId);
    private FakeSyncDispatcher sync;
    private ResilientExecutionEngine engine;
    private FakePlatformBridge bridge;
    private PlayerSpatialIndex index;
    private PacketFrameCoordinator frames;
    private VirtualEntityManager manager;
    private BukkitLifecycleBridge lifecycle;
    private UUID viewer;

    @BeforeEach
    void setUp() {
        Logger logger = Logger.getLogger("ChunkTrackingLifecycleTest");
        logger.setLevel(Level.OFF);
        sync = new FakeSyncDispatcher();
        engine = new ResilientExecutionEngine(logger, sync, 4);
        bridge = new FakePlatformBridge();
        index = new PlayerSpatialIndex(bridge, engine, logger);
        frames = new PacketFrameCoordinator(bridge, engine, index, logger);
        ClientProtocolGate gate = new ClientProtocolGate();
        manager = new VirtualEntityManager(bridge, engine, index, frames, gate, 50, ExecutionMode.VIRTUAL);
        SoundDispatcher sounds = (SoundDispatcher) Proxy.newProxyInstance(
                SoundDispatcher.class.getClassLoader(), new Class<?>[]{SoundDispatcher.class},
                (proxy, method, args) -> null);
        lifecycle = new BukkitLifecycleBridge(index, gate, frames, manager, sounds);
        viewer = UUID.randomUUID();
        HashMap<UUID, PlayerSnapshot> snapshot = new HashMap<>();
        snapshot.put(viewer, new PlayerSnapshot(viewer, worldId, 0, 64, 0, bridge.createHandle(viewer)));
        index.setSnapshot(snapshot);
    }

    @AfterEach
    void tearDown() {
        manager.despawnAll();
        frames.clearAllPipelines();
        index.shutdown();
        engine.close();
        sync.close();
    }

    private static World proxyWorld(UUID id) {
        return (World) Proxy.newProxyInstance(World.class.getClassLoader(), new Class<?>[]{World.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "getUID" -> id;
                    case "equals" -> proxy == args[0];
                    case "hashCode" -> id.hashCode();
                    default -> null;
                });
    }

    private static Chunk proxyChunk(World world, int x, int z) {
        return (Chunk) Proxy.newProxyInstance(Chunk.class.getClassLoader(), new Class<?>[]{Chunk.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "getX" -> x;
                    case "getZ" -> z;
                    case "getWorld" -> world;
                    case "equals" -> proxy == args[0];
                    case "hashCode" -> 31 * x + z;
                    default -> null;
                });
    }

    private Player player(World in, Set<Long> sent, int sendDistance) {
        return (Player) Proxy.newProxyInstance(Player.class.getClassLoader(), new Class<?>[]{Player.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "getUniqueId" -> viewer;
                    case "isOnline" -> true;
                    case "getWorld" -> in;
                    case "getLocation" -> new Location(in, 8, 64, 8);
                    case "getSendViewDistance" -> sendDistance;
                    case "isChunkSent" -> sent.contains((Long) args[0]);
                    case "equals" -> proxy == args[0];
                    case "hashCode" -> viewer.hashCode();
                    default -> null;
                });
    }

    private static void await(String what, BooleanSupplier condition) {
        long deadline = System.nanoTime() + 10_000_000_000L;
        while (System.nanoTime() < deadline) {
            if (condition.getAsBoolean()) {
                return;
            }
            try {
                Thread.sleep(5);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                fail("interrupted waiting for " + what);
            }
        }
        fail("timed out waiting for " + what);
    }

    @Test
    void chunkEventsSpawnAndRemoveEntitiesThroughTheDrain() {
        Player player = player(world, Set.of(), 8);
        index.chunks().track(viewer, worldId);
        VirtualArmorStandEntity stand = manager.createArmorStand(ScopeId.RUNTIME, 
                EntityPosition.of(worldId, 40, 64, 8), ArmorStandState.DEFAULT);
        stand.addViewer(viewer);
        assertFalse(stand.isRenderedFor(viewer));

        lifecycle.onChunkSent(new PlayerChunkLoadEvent(proxyChunk(world, 2, 0), player));
        await("entity spawned after its chunk was sent", () -> stand.isRenderedFor(viewer));

        lifecycle.onChunkUnsent(new PlayerChunkUnloadEvent(proxyChunk(world, 2, 0), player));
        await("entity removed after its chunk was unloaded", () -> !stand.isRenderedFor(viewer));
    }

    @Test
    void quitLeavesNoChunkEntries() {
        Player player = player(world, Set.of(), 8);
        lifecycle.onChunkSent(new PlayerChunkLoadEvent(proxyChunk(world, 1, 1), player));
        assertEquals(1, index.chunks().size());

        lifecycle.onPlayerQuit(new PlayerQuitEvent(player, (net.kyori.adventure.text.Component) null,
                PlayerQuitEvent.QuitReason.DISCONNECTED));

        assertEquals(0, index.chunks().size());
        assertFalse(index.chunks().isTracked(viewer));
    }

    @Test
    void worldChangeDropsTheOldWorldsChunksAndKeepsChunksAlreadySentForTheNewOne() {
        Player inOld = player(world, Set.of(), 8);
        lifecycle.onChunkSent(new PlayerChunkLoadEvent(proxyChunk(world, 1, 1), inOld));
        assertTrue(index.chunks().allows(viewer, worldId, 1, 1));

        Player inNew = player(otherWorld, Set.of(), 8);
        lifecycle.onWorldChange(new PlayerChangedWorldEvent(inNew, world));

        assertEquals(0, index.chunks().chunkCount(viewer), "old world chunks are gone");
        assertFalse(index.chunks().allows(viewer, worldId, 1, 1));

        lifecycle.onChunkSent(new PlayerChunkLoadEvent(proxyChunk(otherWorld, 5, 5), inNew));
        lifecycle.onWorldChange(new PlayerChangedWorldEvent(inNew, world));
        assertTrue(index.chunks().allows(viewer, otherWorldId, 5, 5), "a chunk sent before the event survives it");
    }

    @Test
    void unloadsFromAnotherWorldAreIgnored() {
        Player player = player(world, Set.of(), 8);
        lifecycle.onChunkSent(new PlayerChunkLoadEvent(proxyChunk(world, 1, 1), player));
        lifecycle.onChunkUnsent(new PlayerChunkUnloadEvent(proxyChunk(otherWorld, 1, 1), player));
        assertTrue(index.chunks().allows(viewer, worldId, 1, 1));
    }

    @Test
    void seedingSamplesTheChunksAlreadySentAroundAnOnlinePlayer() {
        // Player stands in chunk (0, 0); its client holds a 3x3 block and one chunk far outside the sampled square.
        java.util.HashSet<Long> sent = new java.util.HashSet<>();
        for (int x = -1; x <= 1; x++) {
            for (int z = -1; z <= 1; z++) {
                sent.add(Chunk.getChunkKey(x, z));
            }
        }
        sent.add(Chunk.getChunkKey(500, 500));
        index.seedSentChunks(player(world, sent, 2));

        assertEquals(9, index.chunks().chunkCount(viewer));
        assertTrue(index.chunks().allows(viewer, worldId, 1, -1));
        assertFalse(index.chunks().allows(viewer, worldId, 2, 0));
        assertFalse(index.chunks().allows(viewer, worldId, 500, 500));
    }

    @Test
    void seedingWithNoSentChunksLeavesThePlayerUntracked() {
        index.seedSentChunks(player(world, Set.of(), 2));
        assertFalse(index.chunks().isTracked(viewer));
    }

    @Test
    void seededViewerKeepsEntitiesInSentChunksWithoutAnyEvent() {
        java.util.HashSet<Long> sent = new java.util.HashSet<>();
        for (int x = -3; x <= 3; x++) {
            for (int z = -3; z <= 3; z++) {
                sent.add(Chunk.getChunkKey(x, z));
            }
        }
        index.seedSentChunks(player(world, sent, 3));
        VirtualArmorStandEntity near = manager.createArmorStand(ScopeId.RUNTIME, 
                EntityPosition.of(worldId, 30, 64, 0), ArmorStandState.DEFAULT);
        VirtualArmorStandEntity beyond = manager.createArmorStand(ScopeId.RUNTIME, 
                EntityPosition.of(worldId, 300, 64, 0), ArmorStandState.DEFAULT);
        near.addViewer(viewer);
        beyond.addViewer(viewer);
        await("entity in a seeded chunk rendered", () -> near.isRenderedFor(viewer));
        assertFalse(beyond.isRenderedFor(viewer));
    }
}
