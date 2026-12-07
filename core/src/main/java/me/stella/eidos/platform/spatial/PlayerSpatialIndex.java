package me.stella.eidos.platform.spatial;

import me.stella.eidos.execution.primitive.AtomicSlot;
import me.stella.eidos.execution.contract.EidosExecutor;
import me.stella.eidos.execution.contract.ExecutionMode;
import me.stella.eidos.execution.contract.TaskHandle;
import me.stella.eidos.platform.bridge.PlatformBridge;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.entity.Player;
import org.jetbrains.annotations.Nullable;

import java.time.Duration;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * Thread-safe, chunk-bucketed immutable snapshot of online player coordinates and connection handles.
 * Off-thread dispatchers query this index without ever touching Bukkit APIs.
 */
public final class PlayerSpatialIndex {

    public static final long DEFAULT_REFRESH_MILLIS = 500L;

    public static final class WorldSpatialSnapshot {
        public static final WorldSpatialSnapshot EMPTY = new WorldSpatialSnapshot(Map.of(), Map.of());

        private final Map<UUID, PlayerSnapshot> byPlayer;
        private final Map<UUID, Map<Long, List<PlayerSnapshot>>> chunkBucketsByWorld;

        private WorldSpatialSnapshot(Map<UUID, PlayerSnapshot> byPlayer,
                                     Map<UUID, Map<Long, List<PlayerSnapshot>>> chunkBucketsByWorld) {
            this.byPlayer = byPlayer;
            this.chunkBucketsByWorld = chunkBucketsByWorld;
        }

        public static WorldSpatialSnapshot fromMap(Map<UUID, PlayerSnapshot> source) {
            if (source == null || source.isEmpty()) {
                return EMPTY;
            }
            Map<UUID, PlayerSnapshot> immutablePlayers = Map.copyOf(source);
            Map<UUID, Map<Long, List<PlayerSnapshot>>> tempBuckets = new HashMap<>();
            for (PlayerSnapshot pt : immutablePlayers.values()) {
                long key = chunkKey(chunkCoord(pt.x()), chunkCoord(pt.z()));
                tempBuckets
                        .computeIfAbsent(pt.worldId(), ignored -> new HashMap<>())
                        .computeIfAbsent(key, ignored -> new ArrayList<>(4))
                        .add(pt);
            }
            Map<UUID, Map<Long, List<PlayerSnapshot>>> frozenWorlds = new HashMap<>(tempBuckets.size() * 2);
            for (Map.Entry<UUID, Map<Long, List<PlayerSnapshot>>> worldEntry : tempBuckets.entrySet()) {
                Map<Long, List<PlayerSnapshot>> frozenChunks = new HashMap<>(worldEntry.getValue().size() * 2);
                for (Map.Entry<Long, List<PlayerSnapshot>> chunkEntry : worldEntry.getValue().entrySet()) {
                    frozenChunks.put(chunkEntry.getKey(), List.copyOf(chunkEntry.getValue()));
                }
                frozenWorlds.put(worldEntry.getKey(), Map.copyOf(frozenChunks));
            }
            return new WorldSpatialSnapshot(immutablePlayers, Map.copyOf(frozenWorlds));
        }

        public Map<UUID, PlayerSnapshot> byPlayer() {
            return byPlayer;
        }

        @Nullable
        public PlayerSnapshot point(UUID playerId) {
            return playerId == null ? null : byPlayer.get(playerId);
        }

        public int size() {
            return byPlayer.size();
        }

        public List<UUID> nearby(UUID worldId, double x, double y, double z, double radius) {
            if (worldId == null || radius < 0.0d || byPlayer.isEmpty()) {
                return List.of();
            }
            Map<Long, List<PlayerSnapshot>> worldBuckets = chunkBucketsByWorld.get(worldId);
            if (worldBuckets == null || worldBuckets.isEmpty()) {
                return List.of();
            }
            double radiusSq = radius * radius;
            int minCx = chunkCoord(x - radius);
            int maxCx = chunkCoord(x + radius);
            int minCz = chunkCoord(z - radius);
            int maxCz = chunkCoord(z + radius);

            List<UUID> result = new ArrayList<>();
            for (int cx = minCx; cx <= maxCx; cx++) {
                for (int cz = minCz; cz <= maxCz; cz++) {
                    List<PlayerSnapshot> bucket = worldBuckets.get(chunkKey(cx, cz));
                    if (bucket == null) {
                        continue;
                    }
                    for (int i = 0; i < bucket.size(); i++) {
                        PlayerSnapshot pt = bucket.get(i);
                        double dx = pt.x() - x;
                        double dy = pt.y() - y;
                        double dz = pt.z() - z;
                        if ((dx * dx + dy * dy + dz * dz) <= radiusSq) {
                            result.add(pt.playerId());
                        }
                    }
                }
            }
            return result;
        }
    }

    private final PlatformBridge bridge;
    private final EidosExecutor executor;
    private final Logger logger;
    private final long refreshPeriodMillis;
    private final Object updateLock = new Object();
    private final AtomicBoolean refreshInFlight = new AtomicBoolean(false);
    private final AtomicSlot<TaskHandle<?>> refreshTask = AtomicSlot.empty();

    private volatile boolean running;
    private volatile WorldSpatialSnapshot currentSnapshot = WorldSpatialSnapshot.EMPTY;

    public PlayerSpatialIndex(PlatformBridge bridge, EidosExecutor executor, Logger logger) {
        this(bridge, executor, logger, DEFAULT_REFRESH_MILLIS);
    }

    public PlayerSpatialIndex(PlatformBridge bridge, EidosExecutor executor, Logger logger, long refreshPeriodMillis) {
        this.bridge = Objects.requireNonNull(bridge, "bridge cannot be null");
        this.executor = Objects.requireNonNull(executor, "executor cannot be null");
        this.logger = Objects.requireNonNull(logger, "logger cannot be null");
        this.refreshPeriodMillis = Math.max(50L, refreshPeriodMillis);
    }

    public void start() {
        running = true;
        refreshNow();
        refreshTask.provide(() -> executor.scheduleAtFixedRate(
                ExecutionMode.VIRTUAL,
                Duration.ofMillis(refreshPeriodMillis),
                Duration.ofMillis(refreshPeriodMillis),
                this::refreshNow
        ));
    }

    public void refreshNow() {
        if (!running || executor.isClosed()) {
            return;
        }
        if (!refreshInFlight.compareAndSet(false, true)) {
            return;
        }
        executor.supply(ExecutionMode.SYNC, this::captureOnlineSnapshot).whenComplete((next, error) -> {
            refreshInFlight.set(false);
            if (error != null) {
                if (running && !executor.isClosed()) {
                    logger.log(Level.WARNING, "Failed to refresh PlayerSpatialIndex", error);
                }
                return;
            }
            if (running && next != null) {
                synchronized (updateLock) {
                    currentSnapshot = WorldSpatialSnapshot.fromMap(next);
                }
            }
        });
    }

    private Map<UUID, PlayerSnapshot> captureOnlineSnapshot() {
        if (Bukkit.getServer() == null) {
            return Map.of();
        }
        Collection<? extends Player> online = Bukkit.getOnlinePlayers();
        Map<UUID, PlayerSnapshot> next = new HashMap<>(online.size() * 2);
        for (Player player : online) {
            if (player == null || !player.isOnline()) {
                continue;
            }
            Location loc = player.getLocation();
            World world = loc.getWorld();
            if (world == null) {
                continue;
            }
            Object handle = bridge.resolveConnectionHandle(player);
            next.put(player.getUniqueId(), new PlayerSnapshot(
                    player.getUniqueId(), world.getUID(), loc.getX(), loc.getY(), loc.getZ(), handle
            ));
        }
        return next;
    }

    public void seedPlayer(Player player) {
        if (player == null || !player.isOnline()) {
            return;
        }
        Location loc = player.getLocation();
        World world = loc.getWorld();
        if (world == null) {
            return;
        }
        Object handle = bridge.resolveConnectionHandle(player);
        PlayerSnapshot point = new PlayerSnapshot(
                player.getUniqueId(), world.getUID(), loc.getX(), loc.getY(), loc.getZ(), handle
        );
        synchronized (updateLock) {
            Map<UUID, PlayerSnapshot> next = new HashMap<>(currentSnapshot.byPlayer());
            next.put(player.getUniqueId(), point);
            currentSnapshot = WorldSpatialSnapshot.fromMap(next);
        }
    }

    public void removePlayer(UUID playerId) {
        if (playerId == null) {
            return;
        }
        synchronized (updateLock) {
            Map<UUID, PlayerSnapshot> existing = currentSnapshot.byPlayer();
            if (!existing.containsKey(playerId)) {
                return;
            }
            Map<UUID, PlayerSnapshot> next = new HashMap<>(existing);
            next.remove(playerId);
            currentSnapshot = WorldSpatialSnapshot.fromMap(next);
        }
    }

    public void setSnapshot(Map<UUID, PlayerSnapshot> nextSnapshot) {
        synchronized (updateLock) {
            currentSnapshot = WorldSpatialSnapshot.fromMap(nextSnapshot);
        }
    }

    public WorldSpatialSnapshot snapshot() {
        return currentSnapshot;
    }

    @Nullable
    public PlayerSnapshot point(UUID playerId) {
        return currentSnapshot.point(playerId);
    }

    public int size() {
        return currentSnapshot.size();
    }

    public List<UUID> nearby(UUID worldId, double x, double y, double z, double radius) {
        return currentSnapshot.nearby(worldId, x, y, z, radius);
    }

    public void shutdown() {
        running = false;
        refreshTask.cleanupAndClear(TaskHandle::cancel);
        synchronized (updateLock) {
            currentSnapshot = WorldSpatialSnapshot.EMPTY;
        }
    }

    private static int chunkCoord(double coord) {
        return Math.floorDiv((int) Math.floor(coord), 16);
    }

    private static long chunkKey(int chunkX, int chunkZ) {
        return ((long) chunkX << 32) | (chunkZ & 0xFFFFFFFFL);
    }
}
