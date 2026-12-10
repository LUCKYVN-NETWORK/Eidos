package me.stella.eidos.platform.spatial;

import java.util.Collection;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * The chunks each viewer's client holds, as reported by chunk send and unload events. A virtual entity is only
 * shown to a viewer whose client holds the entity's chunk, like vanilla entity tracking.
 * <p>
 * Writes come from the server main thread (event handlers, seeding); reads may come from any thread. A viewer
 * with no entry is untracked: {@link #allows} lets every chunk through, so a runtime that receives no chunk
 * events never hides entities. Each entry belongs to one world; chunks reported for another world replace it,
 * so the set never mixes worlds.
 */
public final class ViewerChunkTracker {

    private static final class Sent {
        final UUID worldId;
        final Set<Long> chunks = ConcurrentHashMap.newKeySet();

        Sent(UUID worldId) {
            this.worldId = worldId;
        }
    }

    private final ConcurrentHashMap<UUID, Sent> byViewer = new ConcurrentHashMap<>();

    public static long key(int chunkX, int chunkZ) {
        return ((long) chunkX << 32) | (chunkZ & 0xFFFFFFFFL);
    }

    /** Records that {@code viewerId}'s client received the chunk. */
    public void markSent(UUID viewerId, UUID worldId, int chunkX, int chunkZ) {
        if (viewerId == null || worldId == null) {
            return;
        }
        entryFor(viewerId, worldId).chunks.add(key(chunkX, chunkZ));
    }

    /** Records that {@code viewerId}'s client dropped the chunk; chunks of another world are ignored. */
    public void markUnsent(UUID viewerId, UUID worldId, int chunkX, int chunkZ) {
        if (viewerId == null || worldId == null) {
            return;
        }
        Sent sent = byViewer.get(viewerId);
        if (sent != null && sent.worldId.equals(worldId)) {
            sent.chunks.remove(key(chunkX, chunkZ));
        }
    }

    /**
     * Starts tracking {@code viewerId} in {@code worldId} with no chunks when it is not tracked yet, so that
     * nothing shows before its first chunk arrives. An existing entry for the same world is kept.
     */
    public void track(UUID viewerId, UUID worldId) {
        if (viewerId != null && worldId != null) {
            entryFor(viewerId, worldId);
        }
    }

    /** Replaces the viewer's chunks with {@code keys} (see {@link #key}) in {@code worldId}. */
    public void replace(UUID viewerId, UUID worldId, Collection<Long> keys) {
        if (viewerId == null || worldId == null) {
            return;
        }
        Sent next = new Sent(worldId);
        next.chunks.addAll(keys);
        byViewer.put(viewerId, next);
    }

    /** Drops the viewer's chunks when they belong to a world other than {@code worldId}. */
    public void worldChanged(UUID viewerId, UUID worldId) {
        if (viewerId == null || worldId == null) {
            return;
        }
        byViewer.computeIfPresent(viewerId, (ignored, sent) -> sent.worldId.equals(worldId) ? sent : new Sent(worldId));
    }

    public void forget(UUID viewerId) {
        if (viewerId != null) {
            byViewer.remove(viewerId);
        }
    }

    public void clear() {
        byViewer.clear();
    }

    public boolean isTracked(UUID viewerId) {
        return viewerId != null && byViewer.containsKey(viewerId);
    }

    /** Number of viewers with an entry. */
    public int size() {
        return byViewer.size();
    }

    /** Number of chunks held for the viewer; {@code 0} when untracked. */
    public int chunkCount(UUID viewerId) {
        Sent sent = viewerId == null ? null : byViewer.get(viewerId);
        return sent == null ? 0 : sent.chunks.size();
    }

    /**
     * Whether an entity in the given chunk may be shown to the viewer: always for an untracked viewer,
     * otherwise only when the viewer's client holds that chunk in {@code worldId}.
     */
    public boolean allows(UUID viewerId, UUID worldId, int chunkX, int chunkZ) {
        Sent sent = byViewer.get(Objects.requireNonNull(viewerId, "viewerId"));
        if (sent == null) {
            return true;
        }
        return sent.worldId.equals(worldId) && sent.chunks.contains(key(chunkX, chunkZ));
    }

    private Sent entryFor(UUID viewerId, UUID worldId) {
        Sent sent = byViewer.get(viewerId);
        if (sent != null && sent.worldId.equals(worldId)) {
            return sent;
        }
        return byViewer.compute(viewerId, (ignored, current) ->
                current != null && current.worldId.equals(worldId) ? current : new Sent(worldId));
    }
}
