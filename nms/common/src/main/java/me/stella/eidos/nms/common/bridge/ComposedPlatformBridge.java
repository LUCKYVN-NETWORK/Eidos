package me.stella.eidos.nms.common.bridge;

import me.stella.eidos.effects.hud.BossBarPatch;
import me.stella.eidos.nms.common.compose.BundleComposer;
import me.stella.eidos.nms.common.compose.EntityPacketComposer;
import me.stella.eidos.nms.common.compose.HudComposer;
import me.stella.eidos.nms.common.compose.PacketBudget;
import me.stella.eidos.nms.common.contract.ConnectionAccess;
import me.stella.eidos.nms.common.contract.EffectPackets;
import me.stella.eidos.nms.common.contract.EntityPackets;
import me.stella.eidos.nms.common.contract.HudPackets;
import me.stella.eidos.nms.common.contract.VersionBindings;
import me.stella.eidos.nms.common.contract.WorldPackets;
import me.stella.eidos.platform.bridge.ItemNbtBridge;
import me.stella.eidos.platform.bridge.PlatformBridge;
import me.stella.eidos.platform.bridge.SoundAssetSource;
import me.stella.eidos.runtime.entity.VirtualEntityType;
import me.stella.eidos.runtime.model.ArmorStandState;
import me.stella.eidos.runtime.model.DisplayAppearance;
import me.stella.eidos.runtime.model.EntityPosition;
import me.stella.eidos.runtime.model.TextAppearance;
import me.stella.eidos.runtime.model.Transform;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.title.Title;
import org.bukkit.Material;
import org.bukkit.Particle;
import org.bukkit.Sound;
import org.bukkit.SoundCategory;
import org.bukkit.World;
import org.bukkit.entity.Player;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;
import org.jetbrains.annotations.Nullable;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

/**
 * {@link PlatformBridge} assembled from a version's {@link VersionBindings}. This class and everything it
 * calls in {@code nms.common} is free of NMS and CraftBukkit types; each version module compiles its
 * facets against its own server jar and only supplies them through the constructor.
 * <p>
 * Facet fields are final and each server loads exactly one version module, so every facet call site
 * sees a single receiver type and is inlined by the JIT.
 */
public abstract class ComposedPlatformBridge implements PlatformBridge {

    private final VersionBindings bindings;
    private final EntityPackets entities;
    private final HudPackets hud;
    private final WorldPackets world;
    private final EffectPackets effects;
    private final ConnectionAccess connections;
    private final ItemNbtBridge itemNbt;
    private final EntityPacketComposer entityComposer;
    private final BundleComposer bundleComposer;
    private final HudComposer hudComposer;
    private final PacketBudget budget;

    protected ComposedPlatformBridge(VersionBindings bindings) {
        this.bindings = Objects.requireNonNull(bindings, "bindings");
        this.entities = bindings.entities();
        this.hud = bindings.hud();
        this.world = bindings.world();
        this.effects = bindings.effects();
        this.connections = bindings.connections();
        this.itemNbt = bindings.itemNbt();
        this.entityComposer = new EntityPacketComposer(entities);
        this.bundleComposer = new BundleComposer(bindings.bundles());
        this.hudComposer = new HudComposer(hud, bundleComposer);
        this.budget = new PacketBudget(bindings.bundles());
    }

    // ------------------------------------------------------------------ identity & lifecycle

    @Override
    public final int protocolKey() {
        return bindings.protocolKey();
    }

    @Override
    public final String targetVersion() {
        return bindings.targetVersion();
    }

    @Override
    public final SoundAssetSource soundAssets() {
        return bindings.soundAssets();
    }

    /**
     * Fails with every unresolved binding listed, so an incompatible server is rejected at enable time.
     */
    @Override
    public void verifyCompatibility() {
        List<String> missing = bindings.missingBindings().get();
        if (!missing.isEmpty()) {
            throw new IllegalStateException("Bridge " + targetVersion() + " cannot bind " + missing.size()
                    + " member(s) on this server: " + String.join(", ", missing));
        }
    }

    @Override
    public final int nextEntityId() {
        return entities.nextEntityId();
    }

    // ------------------------------------------------------------------ connections

    @Override
    @Nullable
    public final Object resolveConnectionHandle(Player viewer) {
        return viewer == null ? null : connections.resolve(viewer);
    }

    @Override
    public final boolean isHandleConnected(@Nullable Object handle) {
        return connections.isConnected(handle);
    }

    @Override
    public final boolean isHandleWritable(@Nullable Object handle) {
        return connections.isWritable(handle);
    }

    @Override
    public final long pendingOutboundBytes(@Nullable Object handle) {
        return connections.pendingOutboundBytes(handle);
    }

    @Override
    public final void sendPacket(Player viewer, Object packet) {
        if (packet == null || viewer == null || !viewer.isOnline()) {
            return;
        }
        Object handle = connections.resolve(viewer);
        if (handle != null && connections.isConnected(handle)) {
            connections.send(handle, packet);
        }
    }

    @Override
    public final void sendPacketToHandle(@Nullable Object handle, Object packet) {
        if (packet != null && handle != null && connections.isConnected(handle)) {
            connections.send(handle, packet);
        }
    }

    // ------------------------------------------------------------------ bundles & budgets

    @Override
    public final int packetCount(@Nullable List<Object> packets) {
        return bundleComposer.packetCount(packets);
    }

    @Override
    public final int estimatePacketBytes(@Nullable Object packet) {
        return budget.estimateBytes(packet);
    }

    @Override
    public final List<Object> coalesce(List<Object> packets) {
        return bundleComposer.coalesceBounded(packets, MAX_BUNDLE_PACKETS);
    }

    @Override
    public final List<Object> coalesceBounded(List<Object> packets, int maxPacketsPerBundle) {
        return bundleComposer.coalesceBounded(packets, maxPacketsPerBundle);
    }

    // ------------------------------------------------------------------ entities

    @Override
    public final Object createAddEntityPacket(int entityId, UUID entityUuid, VirtualEntityType type,
                                              double x, double y, double z, float yaw, float pitch) {
        return entities.addEntity(entityId, entityUuid, type, x, y, z, yaw, pitch);
    }

    @Override
    public final Object createPositionSyncPacket(int entityId, double x, double y, double z, float yaw, float pitch) {
        return entities.positionSync(entityId, x, y, z, yaw, pitch);
    }

    @Override
    public final Object createRelativeMovePacket(int entityId, short dx, short dy, short dz,
                                                 byte yawByte, byte pitchByte, boolean hasPos, boolean hasRot) {
        return entities.relativeMove(entityId, dx, dy, dz, yawByte, pitchByte, hasPos, hasRot);
    }

    @Override
    public final Object createHeadRotationPacket(int entityId, float yaw) {
        return entities.headRotation(entityId, yaw);
    }

    @Override
    public final Object createRemoveEntitiesPacket(int[] entityIds) {
        return entities.removeEntities(entityIds);
    }

    @Override
    public final Object createEntityMotionPacket(int entityId, double vx, double vy, double vz) {
        return entities.motion(entityId, vx, vy, vz);
    }

    @Override
    public final List<Object> createArmorStandSpawnPackets(int entityId, UUID uuid, EntityPosition pos,
                                                           ArmorStandState state) {
        return entityComposer.armorStandSpawn(entityId, uuid, pos, state);
    }

    @Override
    public final List<Object> createArmorStandMetadataPackets(int entityId, ArmorStandState state) {
        return entityComposer.armorStandMetadata(entityId, state);
    }

    @Override
    public final Object createArmorStandScalePacket(int entityId, double scale) {
        return entities.scaleAttribute(entityId, scale);
    }

    @Override
    public final Object createEquipmentPacket(int entityId, Map<EquipmentSlot, ItemStack> equipment) {
        return entities.equipment(entityId, equipment);
    }

    @Override
    public final Object createPassengersPacket(int entityId, int[] passengerIds) {
        return entities.passengers(entityId, passengerIds);
    }

    @Override
    public final List<Object> createDisplaySpawnPackets(int entityId, UUID uuid, VirtualEntityType type,
                                                        EntityPosition pos, Transform transform,
                                                        DisplayAppearance appearance, @Nullable TextAppearance text,
                                                        @Nullable Material blockMaterial, @Nullable String blockData,
                                                        @Nullable ItemStack item, int itemDisplayContext,
                                                        int teleportDuration) {
        return entityComposer.displaySpawn(entityId, uuid, type, pos, transform, appearance, text,
                blockMaterial, blockData, item, itemDisplayContext, teleportDuration);
    }

    @Override
    @Nullable
    public final Object createDisplayTransformPacket(int entityId, @Nullable Transform previous,
                                                     Transform next, boolean startInterpolation) {
        return entityComposer.displayTransform(entityId, previous, next, startInterpolation);
    }

    @Override
    public final Object createDisplayAppearancePacket(int entityId, DisplayAppearance appearance,
                                                      int interpolationDuration) {
        return entityComposer.displayAppearance(entityId, appearance, interpolationDuration);
    }

    @Override
    public final Object createDisplayTextPacket(int entityId, TextAppearance text) {
        return entityComposer.displayText(entityId, text);
    }

    @Override
    @Nullable
    public final Object createDisplayContentPacket(int entityId, VirtualEntityType type, @Nullable Material blockMaterial,
                                                   @Nullable String blockData, @Nullable ItemStack item,
                                                   int itemDisplayContext) {
        return entityComposer.displayContent(entityId, type, blockMaterial, blockData, item, itemDisplayContext);
    }

    @Override
    public final Object createDisplayTeleportDurationPacket(int entityId, int teleportDuration) {
        return entityComposer.displayTeleportDuration(entityId, teleportDuration);
    }

    @Override
    public final List<Object> createItemEntitySpawnPackets(int entityId, UUID uuid, EntityPosition pos,
                                                           ItemStack item, boolean gravity) {
        return entityComposer.itemEntitySpawn(entityId, uuid, pos, item, gravity);
    }

    @Override
    public final Object createItemEntityMetadataPacket(int entityId, ItemStack item, boolean gravity) {
        return entityComposer.itemEntityMetadata(entityId, item, gravity);
    }

    // ------------------------------------------------------------------ sounds & particles

    @Override
    @Nullable
    public final Object createSoundPacket(Sound sound, SoundCategory category, double x, double y, double z,
                                          float volume, float pitch, long seed) {
        return effects.sound(sound, category, x, y, z, volume, pitch, seed);
    }

    @Override
    @Nullable
    public final Object createSoundPacketByKey(String soundKey, SoundCategory category, double x, double y, double z,
                                               float volume, float pitch, long seed) {
        return effects.soundByKey(soundKey, category, x, y, z, volume, pitch, seed);
    }

    @Override
    @Nullable
    public final Object createParticlePacket(Particle particle, @Nullable Object data,
                                             boolean overrideLimiter, boolean alwaysShow,
                                             double x, double y, double z, float dx, float dy, float dz,
                                             float speed, int count) {
        return effects.particle(particle, data, overrideLimiter, alwaysShow, x, y, z, dx, dy, dz, speed, count);
    }

    // ------------------------------------------------------------------ HUD

    @Override
    public final Object createActionBarPacket(Component text) {
        return hud.actionBar(text == null ? Component.empty() : text);
    }

    @Override
    public final List<Object> createTitlePackets(Title title) {
        return hudComposer.title(title);
    }

    @Override
    public final Object createClearTitlePacket(boolean resetTimes) {
        return hud.clearTitles(resetTimes);
    }

    @Override
    @Nullable
    public final Object createBossBarPacket(BossBarPatch patch) {
        return patch == null ? null : hud.bossBar(patch);
    }

    @Override
    public final Object createScreenTintPacket(double centerX, double centerZ, int intensity) {
        return hudComposer.screenTint(centerX, centerZ, intensity);
    }

    @Override
    @Nullable
    public final Object createBorderRevertPacket(World world) {
        return world == null ? null : hud.restoreBorder(world);
    }

    // ------------------------------------------------------------------ world

    @Override
    @Nullable
    public final Object createFakeBlockPacket(int x, int y, int z, Material material, @Nullable String blockData) {
        return world.blockUpdate(x, y, z, material, blockData);
    }

    @Override
    public final Object createChunkRenderDistancePacket(int viewDistance) {
        return world.chunkRadius(clampDistance(viewDistance));
    }

    @Override
    public final Object createSimulationDistancePacket(int simulationDistance) {
        return world.simulationDistance(clampDistance(simulationDistance));
    }

    @Override
    @Nullable
    public final Path dimensionPath(World world) {
        return world == null ? null : this.world.dimensionPath(world);
    }

    // ------------------------------------------------------------------ item NBT

    @Override
    @Nullable
    public final ItemStack deserializeItemFromNamedRootNbt(byte[] namedRootCompound) {
        return itemNbt.deserializeItemFromNamedRootNbt(namedRootCompound);
    }

    @Override
    public final byte @Nullable [] serializeItemToNamedRootNbt(ItemStack item) {
        return itemNbt.serializeItemToNamedRootNbt(item);
    }

    @Override
    public final void releaseRegistryCache() {
        itemNbt.releaseRegistryCache();
    }

    private static int clampDistance(int chunks) {
        return Math.max(2, Math.min(32, chunks));
    }
}
