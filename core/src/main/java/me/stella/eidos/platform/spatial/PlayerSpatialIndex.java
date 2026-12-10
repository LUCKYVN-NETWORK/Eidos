package me.stella.eidos.platform.spatial;

import me.stella.eidos.execution.primitive.AtomicSlot;
import me.stella.eidos.execution.contract.EngineExecutor;
import me.stella.eidos.execution.contract.ExecutionMode;
import me.stella.eidos.execution.contract.TaskHandle;
import me.stella.eidos.execution.flow.LaneFlow;
import me.stella.eidos.platform.bridge.PlatformBridge;
import org.bukkit.Bukkit;
import org.bukkit.Chunk;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.entity.Player;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.Nullable;

import java.time.Duration;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;
import java.util.function.Supplier;
import java.util.logging.Logger;

/**
 * Thread-safe, chunk-bucketed immutable snapshot of online player coordinates and connection handles.
 * Off-thread dispatchers query this index without ever touching Bukkit APIs.
 */
public final class PlayerSpatialIndex implements PlayerLocator {

    public static final long DEFAULT_REFRESH_MILLIS = 100L;

    public static final class WorldSpatialSnapshot {
        public static final WorldSpatialSnapshot EMPTY = new WorldSpatialSnapshot(Map.of(), Map.of());

        private final Map<UUID, PlayerSnapshot> byPlayer;
        private final Map<UUID, Map<Long, List<PlayerSnapshot>>> chunkBucketsByWorld;

        private WorldSpatialSnapshot(Map<UUID, PlayerSnapshot> byPlayer,
                                     Map<UUID, Map<Long, List<PlayerSnapshot>>> chunkBucketsByWorld) {
            this.byPlayer = byPlayer;
            this.chunkBucketsByWorld = chunkBucketsByWorld;
        }

        /**
         * Builds a snapshot from a list of points; a later point for the same player wins.
         */
        public static WorldSpatialSnapshot fromSnapshots(List<PlayerSnapshot> points) {
            if (points == null || points.isEmpty()) {
                return EMPTY;
            }
            Map<UUID, PlayerSnapshot> byId = HashMap.newHashMap(points.size());
            for (PlayerSnapshot point : points) {
                byId.put(point.playerId(), point);
            }
            return fromMap(byId);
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

        /**
         * A snapshot equal to this one with {@code point} added, or moved if the player is already present.
         * Copies the player map and the affected world's chunk map; unaffected buckets are shared, so the
         * cost is O(players + chunks in that world) with no rehashing of bucket contents.
         */
        public WorldSpatialSnapshot withPoint(PlayerSnapshot point) {
            Objects.requireNonNull(point, "point");
            Map<UUID, PlayerSnapshot> players = HashMap.newHashMap(byPlayer.size() + 1);
            players.putAll(byPlayer);
            PlayerSnapshot previous = players.put(point.playerId(), point);
            Map<UUID, Map<Long, List<PlayerSnapshot>>> worlds = new HashMap<>(chunkBucketsByWorld);
            if (previous != null) {
                removeFromBucket(worlds, previous);
            }
            addToBucket(worlds, point);
            return new WorldSpatialSnapshot(Collections.unmodifiableMap(players), Collections.unmodifiableMap(worlds));
        }

        /**
         * A snapshot equal to this one without {@code playerId}; this snapshot itself when absent.
         */
        public WorldSpatialSnapshot withoutPlayer(UUID playerId) {
            PlayerSnapshot previous = playerId == null ? null : byPlayer.get(playerId);
            if (previous == null) {
                return this;
            }
            if (byPlayer.size() == 1) {
                return EMPTY;
            }
            Map<UUID, PlayerSnapshot> players = new HashMap<>(byPlayer);
            players.remove(playerId);
            Map<UUID, Map<Long, List<PlayerSnapshot>>> worlds = new HashMap<>(chunkBucketsByWorld);
            removeFromBucket(worlds, previous);
            return new WorldSpatialSnapshot(Collections.unmodifiableMap(players), Collections.unmodifiableMap(worlds));
        }

        /** {@code worlds} is a private copy; the chunk map and bucket it touches are replaced, never mutated. */
        private static void removeFromBucket(Map<UUID, Map<Long, List<PlayerSnapshot>>> worlds, PlayerSnapshot point) {
            Map<Long, List<PlayerSnapshot>> chunks = worlds.get(point.worldId());
            if (chunks == null) {
                return;
            }
            long key = chunkKey(chunkCoord(point.x()), chunkCoord(point.z()));
            List<PlayerSnapshot> bucket = chunks.get(key);
            if (bucket == null) {
                return;
            }
            List<PlayerSnapshot> remaining = new ArrayList<>(bucket.size());
            for (int i = 0; i < bucket.size(); i++) {
                PlayerSnapshot candidate = bucket.get(i);
                if (!candidate.playerId().equals(point.playerId())) {
                    remaining.add(candidate);
                }
            }
            Map<Long, List<PlayerSnapshot>> nextChunks = new HashMap<>(chunks);
            if (remaining.isEmpty()) {
                nextChunks.remove(key);
            } else {
                nextChunks.put(key, List.copyOf(remaining));
            }
            if (nextChunks.isEmpty()) {
                worlds.remove(point.worldId());
            } else {
                worlds.put(point.worldId(), Collections.unmodifiableMap(nextChunks));
            }
        }

        private static void addToBucket(Map<UUID, Map<Long, List<PlayerSnapshot>>> worlds, PlayerSnapshot point) {
            Map<Long, List<PlayerSnapshot>> chunks = worlds.get(point.worldId());
            Map<Long, List<PlayerSnapshot>> nextChunks = chunks == null ? new HashMap<>() : new HashMap<>(chunks);
            long key = chunkKey(chunkCoord(point.x()), chunkCoord(point.z()));
            List<PlayerSnapshot> bucket = nextChunks.get(key);
            if (bucket == null) {
                nextChunks.put(key, List.of(point));
            } else {
                List<PlayerSnapshot> grown = new ArrayList<>(bucket.size() + 1);
                grown.addAll(bucket);
                grown.add(point);
                nextChunks.put(key, List.copyOf(grown));
            }
            worlds.put(point.worldId(), Collections.unmodifiableMap(nextChunks));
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
    private final EngineExecutor executor;
    private final long refreshPeriodMillis;
    private final Object updateLock = new Object();
    private final AtomicBoolean refreshInFlight = new AtomicBoolean(false);
    private final AtomicSlot<TaskHandle<?>> refreshTask = AtomicSlot.empty();
    private final Supplier<List<PlayerSnapshot>> capture;
    /** Main thread captures, a virtual thread builds and publishes; built once, fired per refresh. */
    private final LaneFlow<Void, Void> refreshFlow;
    private final Consumer<Throwable> refreshFailed = this::refreshFailed;

    // Guarded by updateLock. Seeds and removals made after a refresh captured are re-applied when it
    // publishes, so a stale capture never resurrects a player who quit or drops one who joined.
    private boolean refreshCaptured;
    private boolean replacedSinceCapture;
    private final Map<UUID, Optional<PlayerSnapshot>> changedSinceCapture = new HashMap<>();

    private final ViewerChunkTracker chunkTracker = new ViewerChunkTracker();

    private volatile boolean running;
    private volatile @Nullable Consumer<Collection<UUID>> movementListener;
    private volatile @Nullable Consumer<WorldSpatialSnapshot> snapshotListener;
    private volatile WorldSpatialSnapshot currentSnapshot = WorldSpatialSnapshot.EMPTY;

    public PlayerSpatialIndex(PlatformBridge bridge, EngineExecutor executor, Logger logger) {
        this(bridge, executor, logger, DEFAULT_REFRESH_MILLIS);
    }

    public PlayerSpatialIndex(PlatformBridge bridge, EngineExecutor executor, Logger logger, long refreshPeriodMillis) {
        this(bridge, executor, logger, refreshPeriodMillis, null);
    }

    /**
     * @param capture reads online players on the main thread; {@code null} reads them from Bukkit
     */
    PlayerSpatialIndex(PlatformBridge bridge, EngineExecutor executor, Logger logger, long refreshPeriodMillis,
                       @Nullable Supplier<List<PlayerSnapshot>> capture) {
        this.bridge = Objects.requireNonNull(bridge, "bridge cannot be null");
        this.executor = Objects.requireNonNull(executor, "executor cannot be null");
        Objects.requireNonNull(logger, "logger cannot be null");
        this.refreshPeriodMillis = Math.max(50L, refreshPeriodMillis);
        this.capture = capture != null ? capture : this::captureOnlinePlayers;
        this.refreshFlow = LaneFlow
                .supply(ExecutionMode.SYNC, this::captureForRefresh)
                .thenApply(ExecutionMode.VIRTUAL, WorldSpatialSnapshot::fromSnapshots)
                .thenAccept(ExecutionMode.VIRTUAL, this::publishRefresh);
    }

    @ApiStatus.Internal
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

    @ApiStatus.Internal
    public void refreshNow() {
        if (!running || executor.isClosed()) {
            return;
        }
        if (!refreshInFlight.compareAndSet(false, true)) {
            return;
        }
        executor.fire(refreshFlow, null, refreshFailed);
    }

    /** Main thread: read positions only; hashing and bucketing happen on a virtual thread. */
    private List<PlayerSnapshot> captureForRefresh() {
        List<PlayerSnapshot> points = capture.get();
        synchronized (updateLock) {
            refreshCaptured = true;
            replacedSinceCapture = false;
            changedSinceCapture.clear();
        }
        return points;
    }

    /**
     * Registers a listener told, after each refresh publishes, which players are in another world or another
     * chunk (16x16 blocks) than in the snapshot it replaced. Runs on the refresh's virtual thread, never on the
     * main thread, and costs O(online players) per refresh. Players who only moved within a chunk, joined or
     * left are not reported. Pass {@code null} to remove it.
     */
    @ApiStatus.Internal
    public void setMovementListener(@Nullable Consumer<Collection<UUID>> listener) {
        this.movementListener = listener;
    }

    private void publishRefresh(WorldSpatialSnapshot built) {
        WorldSpatialSnapshot previous = null;
        WorldSpatialSnapshot published = null;
        try {
            synchronized (updateLock) {
                if (running && !replacedSinceCapture) {
                    previous = currentSnapshot;
                    published = overlay(built, changedSinceCapture);
                    currentSnapshot = published;
                }
                endCapture();
            }
        } finally {
            refreshInFlight.set(false);
        }
        Consumer<Collection<UUID>> listener = movementListener;
        if (listener != null && previous != null) {
            notifyMoved(listener, previous, published);
        }
        Consumer<WorldSpatialSnapshot> publishedListener = snapshotListener;
        if (publishedListener != null && published != null) {
            try {
                publishedListener.accept(published);
            } catch (RuntimeException e) {
                executor.reportUnhandled("PlayerSpatialIndex snapshot listener", e);
            }
        }
    }

    /**
     * Registers a listener handed each snapshot a refresh publishes, after it is visible to queries. Runs on the
     * refresh's virtual thread, never on the main thread. Pass {@code null} to remove it.
     */
    @ApiStatus.Internal
    public void setSnapshotListener(@Nullable Consumer<WorldSpatialSnapshot> listener) {
        this.snapshotListener = listener;
    }

    private void notifyMoved(Consumer<Collection<UUID>> listener,
                             WorldSpatialSnapshot previous,
                             WorldSpatialSnapshot published) {
        if (previous.size() == 0) {
            return;
        }
        List<UUID> moved = null;
        for (PlayerSnapshot now : published.byPlayer().values()) {
            PlayerSnapshot before = previous.point(now.playerId());
            if (before == null) {
                continue;
            }
            if (!before.worldId().equals(now.worldId())
                    || chunkCoord(before.x()) != chunkCoord(now.x())
                    || chunkCoord(before.z()) != chunkCoord(now.z())) {
                if (moved == null) {
                    moved = new ArrayList<>();
                }
                moved.add(now.playerId());
            }
        }
        if (moved != null) {
            try {
                listener.accept(moved);
            } catch (RuntimeException e) {
                executor.reportUnhandled("PlayerSpatialIndex movement listener", e);
            }
        }
    }

    private void refreshFailed(Throwable error) {
        synchronized (updateLock) {
            endCapture();
        }
        refreshInFlight.set(false);
        if (running) {
            // The executor stays quiet once shutdown has begun: a refresh refused then is expected.
            executor.reportUnhandled("PlayerSpatialIndex refresh", error);
        }
    }

    private void endCapture() {
        refreshCaptured = false;
        replacedSinceCapture = false;
        changedSinceCapture.clear();
    }

    /** Each change costs one incremental update; past a handful, one full rebuild is cheaper. */
    private static final int MAX_INCREMENTAL_OVERLAY = 8;

    private static WorldSpatialSnapshot overlay(WorldSpatialSnapshot base, Map<UUID, Optional<PlayerSnapshot>> changes) {
        if (changes.isEmpty()) {
            return base;
        }
        if (changes.size() <= MAX_INCREMENTAL_OVERLAY) {
            WorldSpatialSnapshot out = base;
            for (Map.Entry<UUID, Optional<PlayerSnapshot>> change : changes.entrySet()) {
                out = change.getValue().isPresent()
                        ? out.withPoint(change.getValue().get())
                        : out.withoutPlayer(change.getKey());
            }
            return out;
        }
        Map<UUID, PlayerSnapshot> merged = new HashMap<>(base.byPlayer());
        changes.forEach((id, point) -> {
            if (point.isPresent()) {
                merged.put(id, point.get());
            } else {
                merged.remove(id);
            }
        });
        return WorldSpatialSnapshot.fromMap(merged);
    }

    /** Caller holds updateLock. */
    private void recordChange(UUID playerId, @Nullable PlayerSnapshot point) {
        if (refreshCaptured) {
            changedSinceCapture.put(playerId, Optional.ofNullable(point));
        }
    }

    private List<PlayerSnapshot> captureOnlinePlayers() {
        if (Bukkit.getServer() == null) {
            return List.of();
        }
        Collection<? extends Player> online = Bukkit.getOnlinePlayers();
        List<PlayerSnapshot> next = new ArrayList<>(online.size());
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
            next.add(new PlayerSnapshot(
                    player.getUniqueId(), world.getUID(), loc.getX(), loc.getY(), loc.getZ(), handle, player.getSendViewDistance()
            ));
        }
        return next;
    }

    @ApiStatus.Internal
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
        seed(new PlayerSnapshot(
                player.getUniqueId(), world.getUID(), loc.getX(), loc.getY(), loc.getZ(), handle, player.getSendViewDistance()
        ));
    }

    /**
     * Adds or moves a player to {@code at} instead of where the player currently is; for a teleport event,
     * which fires while the player is still at the origin. Visible to queries as soon as this returns.
     */
    @ApiStatus.Internal
    public void seedPlayer(Player player, Location at) {
        if (player == null || at == null || !player.isOnline()) {
            return;
        }
        World world = at.getWorld();
        if (world == null) {
            return;
        }
        Object handle = bridge.resolveConnectionHandle(player);
        seed(new PlayerSnapshot(
                player.getUniqueId(), world.getUID(), at.getX(), at.getY(), at.getZ(), handle, player.getSendViewDistance()
        ));
    }

    /** Adds or moves one player; visible to queries as soon as this returns. */
    void seed(PlayerSnapshot point) {
        synchronized (updateLock) {
            currentSnapshot = currentSnapshot.withPoint(point);
            recordChange(point.playerId(), point);
        }
    }

    /** The chunks each viewer's client holds; see {@link ViewerChunkTracker}. */
    @ApiStatus.Internal
    public ViewerChunkTracker chunks() {
        return chunkTracker;
    }

    /**
     * Main thread: records the chunks around {@code player} that its client already holds, for players online
     * before chunk events were being observed. Samples {@link Player#isChunkSent(long)} over the square of
     * chunks within the player's send view distance (plus one) of its current chunk. A player with none sampled
     * stays untracked.
     */
    @ApiStatus.Internal
    public void seedSentChunks(Player player) {
        if (player == null || !player.isOnline()) {
            return;
        }
        Location loc = player.getLocation();
        World world = loc.getWorld();
        if (world == null) {
            return;
        }
        int centerX = loc.getBlockX() >> 4;
        int centerZ = loc.getBlockZ() >> 4;
        int radius = Math.max(2, player.getSendViewDistance()) + 1;
        List<Long> held = new ArrayList<>();
        for (int cx = centerX - radius; cx <= centerX + radius; cx++) {
            for (int cz = centerZ - radius; cz <= centerZ + radius; cz++) {
                if (player.isChunkSent(Chunk.getChunkKey(cx, cz))) {
                    held.add(ViewerChunkTracker.key(cx, cz));
                }
            }
        }
        if (!held.isEmpty()) {
            // Nothing sampled means no information: stay untracked rather than hide every entity.
            chunkTracker.replace(player.getUniqueId(), world.getUID(), held);
        }
    }

    @ApiStatus.Internal
    public void removePlayer(UUID playerId) {
        if (playerId == null) {
            return;
        }
        synchronized (updateLock) {
            recordChange(playerId, null);
            currentSnapshot = currentSnapshot.withoutPlayer(playerId);
        }
    }

    @ApiStatus.Internal
    public void setSnapshot(Map<UUID, PlayerSnapshot> nextSnapshot) {
        synchronized (updateLock) {
            currentSnapshot = WorldSpatialSnapshot.fromMap(nextSnapshot);
            replacedSinceCapture = refreshCaptured;
        }
    }

    @ApiStatus.Internal
    public WorldSpatialSnapshot snapshot() {
        return currentSnapshot;
    }

    @Override
    @Nullable
    public PlayerSnapshot point(UUID playerId) {
        return currentSnapshot.point(playerId);
    }

    @Override
    public int size() {
        return currentSnapshot.size();
    }

    @Override
    public List<UUID> nearby(UUID worldId, double x, double y, double z, double radius) {
        return currentSnapshot.nearby(worldId, x, y, z, radius);
    }

    @ApiStatus.Internal
    public void shutdown() {
        running = false;
        refreshTask.cleanupAndClear(TaskHandle::cancel);
        synchronized (updateLock) {
            currentSnapshot = WorldSpatialSnapshot.EMPTY;
        }
        chunkTracker.clear();
    }

    private static int chunkCoord(double coord) {
        return Math.floorDiv((int) Math.floor(coord), 16);
    }

    private static long chunkKey(int chunkX, int chunkZ) {
        return ((long) chunkX << 32) | (chunkZ & 0xFFFFFFFFL);
    }
}
