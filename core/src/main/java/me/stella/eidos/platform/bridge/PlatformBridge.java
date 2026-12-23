package me.stella.eidos.platform.bridge;

import me.stella.eidos.runtime.model.ArmorStandState;
import me.stella.eidos.runtime.model.DisplayAppearance;
import me.stella.eidos.runtime.model.EntityPosition;
import me.stella.eidos.runtime.model.TextAppearance;
import me.stella.eidos.runtime.model.Transform;
import me.stella.eidos.runtime.entity.VirtualEntityType;
import org.bukkit.Material;
import org.bukkit.Particle;
import org.bukkit.Sound;
import org.bukkit.SoundCategory;
import org.bukkit.entity.Player;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;
import org.jetbrains.annotations.Nullable;

import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Version-isolated NMS and packet boundary. All NMS packet types and connection handles are kept
 * opaque ({@code Object}) so {@code eidos-core} has zero NMS compile dependencies.
 * <p>
 * This is engine territory: Eidos selects the implementation for the running server version (1.21.4, 1.21.11 or 26.3)
 * at startup, and its methods build and inspect packets on behalf of the entity, sound, particle and frame
 * systems. Plugins can reach it through {@code EidosService#bridge()} but should prefer the scope, dispatcher and
 * frame APIs; almost nothing here is meant for direct use.
 * <p>
 * Eidos builds packets off the main thread.
 * Packets returned are opaque and must only be handed back to Eidos or to the connection they were built for.
 * The bridge also builds title, action-bar and boss-bar packets ({@link HudPacketBridge}); Eidos never sends
 * them itself.
 */
public interface PlatformBridge extends HudPacketBridge, WorldPacketBridge, ItemNbtBridge {

    int MAX_BUNDLE_PACKETS = 4096;

    int protocolKey();

    String targetVersion();

    /**
     * Eidos runs on Paper only; this is always {@code false}.
     *
     * @deprecated kept for source compatibility; scheduled for removal
     */
    @Deprecated(forRemoval = true)
    default boolean isFolia() {
        return false;
    }

    default PlatformCapabilities capabilities() {
        return PlatformCapabilities.FULL_PAPER;
    }

    /**
     * Engine-only per-version vanilla SFX dictionary source; defaults to {@link SoundAssetSource#NONE}.
     */
    default SoundAssetSource soundAssets() {
        return SoundAssetSource.NONE;
    }

    /**
     * Verifies reflective/NMS bindings at startup; throws if incompatible with the running server.
     */
    default void verifyCompatibility() {
    }

    default void shutdown() {
        releaseRegistryCache();
    }

    int nextEntityId();

    @Nullable
    Object resolveConnectionHandle(Player viewer);

    boolean isHandleConnected(@Nullable Object handle);

    /**
     * Returns whether the underlying network channel is writable (not experiencing write-buffer backpressure).
     */
    default boolean isHandleWritable(@Nullable Object handle) {
        return isHandleConnected(handle);
    }

    /**
     * Returns pending outbound write-buffer bytes for the underlying Netty channel, or {@code -1L} when unavailable.
     */
    default long pendingOutboundBytes(@Nullable Object handle) {
        return -1L;
    }

    /**
     * Returns the total number of logical packets represented by {@code packets}, expanding bundles.
     */
    default int packetCount(@Nullable List<Object> packets) {
        return packets == null ? 0 : packets.size();
    }

    /**
     * Lightweight wire-byte estimate for traffic shaping and burst pacing.
     */
    default int estimatePacketBytes(@Nullable Object packet) {
        return packet == null ? 0 : 64;
    }

    void sendPacket(Player viewer, Object packet);

    default void sendPackets(Player viewer, List<Object> packets) {
        if (packets == null || packets.isEmpty()) {
            return;
        }
        for (int i = 0; i < packets.size(); i++) {
            sendPacket(viewer, packets.get(i));
        }
    }

    void sendPacketToHandle(@Nullable Object handle, Object packet);

    default void sendPacketsToHandle(@Nullable Object handle, List<Object> packets) {
        if (handle == null || packets == null || packets.isEmpty() || !isHandleConnected(handle)) {
            return;
        }
        for (int i = 0; i < packets.size(); i++) {
            sendPacketToHandle(handle, packets.get(i));
        }
    }

    default List<Object> coalesce(List<Object> packets) {
        return packets == null ? List.of() : packets;
    }

    default List<Object> coalesceBounded(List<Object> packets, int maxPacketsPerBundle) {
        return coalesce(packets);
    }

    Object createAddEntityPacket(int entityId, UUID entityUuid, VirtualEntityType type,
                                 double x, double y, double z, float yaw, float pitch);

    Object createPositionSyncPacket(int entityId, double x, double y, double z, float yaw, float pitch);

    Object createRelativeMovePacket(int entityId, short dx, short dy, short dz,
                                    byte yawByte, byte pitchByte, boolean hasPos, boolean hasRot);

    Object createRemoveEntitiesPacket(int[] entityIds);

    Object createEntityMotionPacket(int entityId, double vx, double vy, double vz);

    List<Object> createArmorStandSpawnPackets(int entityId, UUID uuid, EntityPosition pos, ArmorStandState state);

    List<Object> createArmorStandMetadataPackets(int entityId, ArmorStandState state);

    Object createArmorStandScalePacket(int entityId, double scale);

    Object createEquipmentPacket(int entityId, Map<EquipmentSlot, ItemStack> equipment);

    Object createPassengersPacket(int entityId, int[] passengerIds);

    List<Object> createDisplaySpawnPackets(int entityId, UUID uuid, VirtualEntityType type, EntityPosition pos,
                                           Transform transform, DisplayAppearance appearance,
                                           @Nullable TextAppearance text, @Nullable Material blockMaterial,
                                           @Nullable String blockData, @Nullable ItemStack item,
                                           int itemDisplayContext, int teleportDuration);

    @Nullable
    Object createDisplayTransformPacket(int entityId, @Nullable Transform previous,
                                        Transform next, boolean startInterpolation);

    Object createDisplayAppearancePacket(int entityId, DisplayAppearance appearance, int interpolationDuration);

    Object createDisplayTextPacket(int entityId, TextAppearance text);

    /**
     * Metadata packet that replaces what a block or item display shows: the block state of a {@code BLOCK_DISPLAY}
     * (air when both block arguments are null) or the stack and display context of an {@code ITEM_DISPLAY} (an
     * empty stack when {@code item} is null). Returns {@code null} for other entity types.
     */
    @Nullable
    Object createDisplayContentPacket(int entityId, VirtualEntityType type, @Nullable Material blockMaterial,
                                      @Nullable String blockData, @Nullable ItemStack item,
                                      int itemDisplayContext);

    /** Metadata packet that sets how many ticks the client interpolates a display's position changes over. */
    Object createDisplayTeleportDurationPacket(int entityId, int teleportDuration);

    List<Object> createItemEntitySpawnPackets(int entityId, UUID uuid, EntityPosition pos,
                                              ItemStack item, boolean gravity);

    Object createItemEntityMetadataPacket(int entityId, ItemStack item, boolean gravity);

    @Nullable
    Object createSoundPacket(Sound sound, SoundCategory category,
                             double x, double y, double z,
                             float volume, float pitch, long seed);

    @Nullable
    Object createSoundPacketByKey(String soundKey, SoundCategory category,
                                  double x, double y, double z,
                                  float volume, float pitch, long seed);

    @Nullable
    Object createParticlePacket(Particle particle, @Nullable Object data,
                                boolean overrideLimiter, boolean alwaysShow,
                                double x, double y, double z,
                                float dx, float dy, float dz,
                                float speed, int count);
}
