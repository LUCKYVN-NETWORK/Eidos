package me.stella.eidos.platform.lifecycle;

import me.stella.eidos.effects.sfx.runtime.PacketSfxDispatcher;
import me.stella.eidos.effects.sound.PacketSoundDispatcher;
import me.stella.eidos.platform.bridge.ClientProtocolGate;
import me.stella.eidos.platform.network.ConnectionTrafficShaper;
import me.stella.eidos.platform.network.PacketFrameCoordinator;
import me.stella.eidos.platform.spatial.PlayerSpatialIndex;
import me.stella.eidos.runtime.tracking.VirtualEntityManager;
import io.papermc.paper.event.packet.PlayerChunkLoadEvent;
import io.papermc.paper.event.packet.PlayerChunkUnloadEvent;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.event.world.WorldLoadEvent;
import org.bukkit.event.world.WorldUnloadEvent;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerChangedWorldEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.player.PlayerRespawnEvent;
import org.bukkit.event.player.PlayerTeleportEvent;
import org.jetbrains.annotations.Nullable;

import java.util.Objects;
import java.util.UUID;

/**
 * Central Bukkit lifecycle listener maintaining {@link PlayerSpatialIndex}, {@link ClientProtocolGate},
 * {@link PacketFrameCoordinator}, {@link VirtualEntityManager}, and {@link PacketSoundDispatcher} cleanliness.
 */
public final class BukkitLifecycleBridge implements Listener {

    private final PlayerSpatialIndex spatialIndex;
    private final ClientProtocolGate protocolGate;
    private final PacketFrameCoordinator frameCoordinator;
    private final @Nullable ConnectionTrafficShaper trafficShaper;
    private final VirtualEntityManager entityManager;
    private final PacketSoundDispatcher soundDispatcher;
    private final @Nullable PacketSfxDispatcher sfxDispatcher;

    public BukkitLifecycleBridge(PlayerSpatialIndex spatialIndex,
                                 ClientProtocolGate protocolGate,
                                 PacketFrameCoordinator frameCoordinator,
                                 VirtualEntityManager entityManager,
                                 PacketSoundDispatcher soundDispatcher) {
        this(spatialIndex, protocolGate, frameCoordinator, null, entityManager, soundDispatcher, null);
    }

    public BukkitLifecycleBridge(PlayerSpatialIndex spatialIndex,
                                 ClientProtocolGate protocolGate,
                                 PacketFrameCoordinator frameCoordinator,
                                 @Nullable ConnectionTrafficShaper trafficShaper,
                                 VirtualEntityManager entityManager,
                                 PacketSoundDispatcher soundDispatcher) {
        this(spatialIndex, protocolGate, frameCoordinator, trafficShaper, entityManager, soundDispatcher, null);
    }

    public BukkitLifecycleBridge(PlayerSpatialIndex spatialIndex,
                                 ClientProtocolGate protocolGate,
                                 PacketFrameCoordinator frameCoordinator,
                                 @Nullable ConnectionTrafficShaper trafficShaper,
                                 VirtualEntityManager entityManager,
                                 PacketSoundDispatcher soundDispatcher,
                                 @Nullable PacketSfxDispatcher sfxDispatcher) {
        this.spatialIndex = Objects.requireNonNull(spatialIndex, "spatialIndex cannot be null");
        this.protocolGate = Objects.requireNonNull(protocolGate, "protocolGate cannot be null");
        this.frameCoordinator = Objects.requireNonNull(frameCoordinator, "frameCoordinator cannot be null");
        this.trafficShaper = trafficShaper;
        this.entityManager = Objects.requireNonNull(entityManager, "entityManager cannot be null");
        this.soundDispatcher = Objects.requireNonNull(soundDispatcher, "soundDispatcher cannot be null");
        this.sfxDispatcher = sfxDispatcher;
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onPlayerJoin(PlayerJoinEvent event) {
        Player player = event.getPlayer();
        spatialIndex.seedPlayer(player);
        protocolGate.observe(player);
        // From now on nothing shows until the client reports chunks (a chunk event may already have arrived).
        spatialIndex.chunks().track(player.getUniqueId(), player.getWorld().getUID());
        if (entityManager.hasLogicalViews(player.getUniqueId())) {
            entityManager.markBudgetDirty(player.getUniqueId());
        }
    }

    /** A chunk reached the viewer's client: entities in it become eligible. */
    @EventHandler(priority = EventPriority.MONITOR)
    public void onChunkSent(PlayerChunkLoadEvent event) {
        UUID playerId = event.getPlayer().getUniqueId();
        spatialIndex.chunks().markSent(playerId, event.getWorld().getUID(), event.getChunk().getX(), event.getChunk().getZ());
        markIfViewing(playerId);
    }

    /** The viewer's client dropped a chunk: entities in it are removed from that viewer. */
    @EventHandler(priority = EventPriority.MONITOR)
    public void onChunkUnsent(PlayerChunkUnloadEvent event) {
        UUID playerId = event.getPlayer().getUniqueId();
        spatialIndex.chunks().markUnsent(playerId, event.getWorld().getUID(), event.getChunk().getX(), event.getChunk().getZ());
        markIfViewing(playerId);
    }

    private void markIfViewing(UUID playerId) {
        if (entityManager.hasLogicalViews(playerId)) {
            entityManager.markBudgetDirty(playerId);
        }
    }

    /**
     * A same-world teleport moves the viewer without a world change. The event fires before the move, so the
     * index is seeded with the destination and the viewer's render budget is re-ranked from there.
     */
    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onTeleport(PlayerTeleportEvent event) {
        Location to = event.getTo();
        Location from = event.getFrom();
        if (to == null || to.getWorld() == null || !to.getWorld().equals(from.getWorld())) {
            return;
        }
        Player player = event.getPlayer();
        spatialIndex.seedPlayer(player, to);
        entityManager.markBudgetDirty(player.getUniqueId());
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onPlayerQuit(PlayerQuitEvent event) {
        UUID playerId = event.getPlayer().getUniqueId();
        spatialIndex.removePlayer(playerId);
        spatialIndex.chunks().forget(playerId);
        entityManager.handlePlayerQuit(playerId);
        soundDispatcher.forgetPlayer(playerId);
        if (sfxDispatcher != null) {
            sfxDispatcher.forgetPlayer(playerId);
        }
        frameCoordinator.forgetViewer(playerId);
        if (trafficShaper != null) {
            trafficShaper.forgetViewer(playerId);
        }
        protocolGate.forget(playerId);
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onWorldChange(PlayerChangedWorldEvent event) {
        Player player = event.getPlayer();
        spatialIndex.seedPlayer(player);
        // Chunks of the old world are gone; chunks already reported for the new world are kept.
        spatialIndex.chunks().worldChanged(player.getUniqueId(), player.getWorld().getUID());
        entityManager.handlePlayerWorldOrRespawn(player.getUniqueId());
    }

    /**
     * Main thread: reads the entity tracking ranges of every loaded world from {@code spigot.yml}. Worlds
     * loaded later are read by {@link #onWorldLoad}; unreadable configuration leaves the vanilla defaults.
     */
    public void loadTrackingRanges() {
        ConfigurationSection spigot = spigotConfig();
        entityManager.trackingRanges().load(spigot);
        for (World world : Bukkit.getWorlds()) {
            entityManager.trackingRanges().loadWorld(world.getUID(), world.getName(), spigot);
        }
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onWorldLoad(WorldLoadEvent event) {
        World world = event.getWorld();
        entityManager.trackingRanges().loadWorld(world.getUID(), world.getName(), spigotConfig());
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onWorldUnload(WorldUnloadEvent event) {
        entityManager.trackingRanges().forgetWorld(event.getWorld().getUID());
    }

    private static @Nullable ConfigurationSection spigotConfig() {
        try {
            return Bukkit.spigot().getSpigotConfig();
        } catch (RuntimeException | LinkageError e) {
            return null;
        }
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onRespawn(PlayerRespawnEvent event) {
        Player player = event.getPlayer();
        spatialIndex.seedPlayer(player);
        entityManager.handlePlayerWorldOrRespawn(player.getUniqueId());
    }
}
