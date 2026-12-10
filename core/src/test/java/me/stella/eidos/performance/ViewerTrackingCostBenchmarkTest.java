package me.stella.eidos.performance;

import me.stella.eidos.api.ScopeId;
import io.papermc.paper.event.packet.PlayerChunkLoadEvent;
import me.stella.eidos.effects.sound.SoundDispatcher;
import me.stella.eidos.execution.contract.ExecutionMode;
import me.stella.eidos.execution.engine.ResilientExecutionEngine;
import me.stella.eidos.platform.bridge.ClientProtocolGate;
import me.stella.eidos.platform.lifecycle.BukkitLifecycleBridge;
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
import org.bukkit.World;
import org.bukkit.entity.Player;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.logging.Level;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Cost of the per-viewer tracking added around the spatial refresh: the check run after each refresh publishes
 * (off the main thread) and the chunk event handlers (main thread), at 500 online players.
 */
class ViewerTrackingCostBenchmarkTest {

    private static final int PLAYERS = 500;
    private static final int RADIUS = 10;

    @Test
    void publishedSnapshotCheckAndChunkHandlersStayCheapAt500Players() {
        Logger log = Logger.getLogger("ViewerTrackingCost");
        log.setLevel(Level.OFF);
        FakeSyncDispatcher sync = new FakeSyncDispatcher();
        ResilientExecutionEngine engine = new ResilientExecutionEngine(log, sync, 4);
        FakePlatformBridge bridge = new FakePlatformBridge();
        PlayerSpatialIndex index = new PlayerSpatialIndex(bridge, engine, log);
        PacketFrameCoordinator frames = new PacketFrameCoordinator(bridge, engine, index, log);
        ClientProtocolGate gate = new ClientProtocolGate();
        VirtualEntityManager manager = new VirtualEntityManager(bridge, engine, index, frames, gate, 50,
                ExecutionMode.VIRTUAL);
        SoundDispatcher sounds = (SoundDispatcher) Proxy.newProxyInstance(
                SoundDispatcher.class.getClassLoader(), new Class<?>[]{SoundDispatcher.class},
                (proxy, method, args) -> null);
        BukkitLifecycleBridge lifecycle = new BukkitLifecycleBridge(index, gate, frames, manager, sounds);
        try {
            UUID worldId = UUID.randomUUID();
            World world = (World) Proxy.newProxyInstance(World.class.getClassLoader(), new Class<?>[]{World.class},
                    (proxy, method, args) -> method.getName().equals("getUID") ? worldId : null);

            // 500 viewers, each with one entity nearby and ranked once, spread along x.
            Map<UUID, PlayerSnapshot> snapshot = new HashMap<>();
            List<UUID> viewers = new ArrayList<>();
            List<VirtualArmorStandEntity> stands = new ArrayList<>();
            for (int i = 0; i < PLAYERS; i++) {
                UUID id = UUID.randomUUID();
                viewers.add(id);
                snapshot.put(id, new PlayerSnapshot(id, worldId, i * 40.0, 64, 0, bridge.createHandle(id), 10));
                VirtualArmorStandEntity stand = manager.createArmorStand(ScopeId.RUNTIME, 
                        EntityPosition.of(worldId, i * 40.0 + 5, 64, 0), ArmorStandState.DEFAULT);
                stand.addViewer(id);
                stands.add(stand);
            }
            index.setSnapshot(snapshot);
            for (UUID id : viewers) {
                manager.recalculateRenderBudget(id);
            }
            assertEquals(PLAYERS, manager.rankedViewerCount());

            // Check run after each refresh publishes: every viewer stands where it was ranked.
            PlayerSpatialIndex.WorldSpatialSnapshot published = index.snapshot();
            for (int warm = 0; warm < 2_000; warm++) {
                manager.onSnapshotPublished(published);
            }
            int rounds = 20_000;
            long start = System.nanoTime();
            for (int r = 0; r < rounds; r++) {
                manager.onSnapshotPublished(published);
            }
            double checkMicros = (System.nanoTime() - start) / 1_000.0 / rounds;

            // Chunk send events as a mass join would deliver them: (2 x 10 + 1)^2 chunks per player.
            Player probe = (Player) Proxy.newProxyInstance(Player.class.getClassLoader(), new Class<?>[]{Player.class},
                    (proxy, method, args) -> method.getName().equals("getUniqueId") ? viewers.get(0) : null);
            List<PlayerChunkLoadEvent> events = new ArrayList<>();
            for (int cx = -RADIUS; cx <= RADIUS; cx++) {
                for (int cz = -RADIUS; cz <= RADIUS; cz++) {
                    final int x = cx;
                    final int z = cz;
                    Chunk chunk = (Chunk) Proxy.newProxyInstance(Chunk.class.getClassLoader(), new Class<?>[]{Chunk.class},
                            (proxy, method, args) -> switch (method.getName()) {
                                case "getX" -> x;
                                case "getZ" -> z;
                                case "getWorld" -> world;
                                default -> null;
                            });
                    events.add(new PlayerChunkLoadEvent(chunk, probe));
                }
            }
            for (int warm = 0; warm < 200; warm++) {
                for (PlayerChunkLoadEvent event : events) {
                    lifecycle.onChunkSent(event);
                }
            }
            int passes = 2_000;
            start = System.nanoTime();
            for (int p = 0; p < passes; p++) {
                for (PlayerChunkLoadEvent event : events) {
                    lifecycle.onChunkSent(event);
                }
            }
            long handled = (long) passes * events.size();
            double handlerNanos = (System.nanoTime() - start) / (double) handled;

            System.out.printf("[ViewerTracking] %d players: post-refresh check %.1f us per refresh (off main thread);"
                            + " chunk event handler %.0f ns per event (main thread, includes proxy-based event"
                            + " accessors), mass join of %d players = %d events = %.1f ms%n",
                    PLAYERS, checkMicros, handlerNanos, PLAYERS, PLAYERS * events.size(),
                    handlerNanos * PLAYERS * events.size() / 1_000_000.0);

            assertTrue(checkMicros < 1_000.0, "post-refresh check regressed: " + checkMicros + " us");
            assertTrue(handlerNanos < 20_000.0, "chunk handler regressed: " + handlerNanos + " ns");
        } finally {
            manager.despawnAll();
            frames.clearAllPipelines();
            index.shutdown();
            engine.close();
            sync.close();
        }
    }
}
