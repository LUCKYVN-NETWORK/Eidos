package me.stella.eidos.platform.lifecycle;

import me.stella.eidos.api.ScopeId;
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
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.entity.Player;
import org.bukkit.event.player.PlayerTeleportEvent;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.UUID;
import java.util.function.BooleanSupplier;
import java.util.logging.Level;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.fail;

class TeleportRerankTest {

    private static final int LIMIT = 5;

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
    private final List<VirtualArmorStandEntity> stands = new ArrayList<>();
    private UUID viewer;
    private Player player;

    @BeforeEach
    void setUp() {
        Logger logger = Logger.getLogger("TeleportRerankTest");
        logger.setLevel(Level.OFF);
        sync = new FakeSyncDispatcher();
        engine = new ResilientExecutionEngine(logger, sync, 4);
        bridge = new FakePlatformBridge();
        index = new PlayerSpatialIndex(bridge, engine, logger);
        frames = new PacketFrameCoordinator(bridge, engine, index, logger);
        ClientProtocolGate gate = new ClientProtocolGate();
        manager = new VirtualEntityManager(bridge, engine, index, frames, gate, LIMIT, ExecutionMode.VIRTUAL);
        SoundDispatcher sounds = (SoundDispatcher) Proxy.newProxyInstance(
                SoundDispatcher.class.getClassLoader(), new Class<?>[]{SoundDispatcher.class},
                (proxy, method, args) -> null);
        lifecycle = new BukkitLifecycleBridge(index, gate, frames, manager, sounds);

        viewer = UUID.randomUUID();
        player = proxyPlayer(viewer, new Location(world, 0, 64, 0));
        HashMap<UUID, PlayerSnapshot> snapshot = new HashMap<>();
        snapshot.put(viewer, new PlayerSnapshot(viewer, worldId, 0, 64, 0, bridge.createHandle(viewer)));
        index.setSnapshot(snapshot);
        for (int i = 0; i < 100; i++) {
            VirtualArmorStandEntity stand = manager.createArmorStand(ScopeId.RUNTIME, 
                    EntityPosition.of(worldId, i * 10.0, 64, 0), ArmorStandState.DEFAULT);
            stand.addViewer(viewer);
            stands.add(stand);
        }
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
                    case "toString" -> "world-" + id;
                    default -> null;
                });
    }

    /** A player still standing at {@code where}: a teleport event fires before the move. */
    private static Player proxyPlayer(UUID id, Location where) {
        return (Player) Proxy.newProxyInstance(Player.class.getClassLoader(), new Class<?>[]{Player.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "getUniqueId" -> id;
                    case "isOnline" -> true;
                    case "getLocation" -> where.clone();
                    case "getSendViewDistance" -> 10;
                    case "equals" -> proxy == args[0];
                    case "hashCode" -> id.hashCode();
                    case "toString" -> "player-" + id;
                    default -> null;
                });
    }

    private boolean rendersExactly(int from, int toExclusive) {
        for (int i = 0; i < stands.size(); i++) {
            boolean expected = i >= from && i < toExclusive;
            if (stands.get(i).isRenderedFor(viewer) != expected) {
                return false;
            }
        }
        return true;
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
    void sameWorldTeleportRanksFromTheDestination() {
        await("nearest set rendered at the origin", () -> rendersExactly(0, LIMIT));

        Location from = new Location(world, 0, 64, 0);
        Location to = new Location(world, 900, 64, 0);
        lifecycle.onTeleport(new PlayerTeleportEvent(player, from, to));

        assertEquals(900.0, index.point(viewer).x(), "the index holds the destination at once");
        await("nearest set rendered at the destination", () -> rendersExactly(88, 93));
    }

    @Test
    void crossWorldTeleportIsLeftToTheWorldChangeHandler() {
        await("nearest set rendered at the origin", () -> rendersExactly(0, LIMIT));

        lifecycle.onTeleport(new PlayerTeleportEvent(player, new Location(world, 0, 64, 0),
                new Location(otherWorld, 900, 64, 0)));

        assertEquals(0.0, index.point(viewer).x());
        assertEquals(worldId, index.point(viewer).worldId());
        assertFalse(manager.isGlobalViewerBlacklisted(viewer));
    }
}
