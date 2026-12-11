package me.stella.eidos.testsupport;

import me.stella.eidos.effects.hud.BossBarPatch;
import me.stella.eidos.platform.bridge.PlatformBridge;
import me.stella.eidos.runtime.model.ArmorStandState;
import me.stella.eidos.runtime.model.DisplayAppearance;
import me.stella.eidos.runtime.model.EntityPosition;
import me.stella.eidos.runtime.model.TextAppearance;
import me.stella.eidos.runtime.model.Transform;
import me.stella.eidos.runtime.entity.VirtualEntityType;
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

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.LongAdder;

/**
 * Recording {@link PlatformBridge} fake for offline unit, concurrency, and lifecycle tests.
 */
public final class FakePlatformBridge implements PlatformBridge {

    public record FakeConnection(UUID playerId) {
    }

    public record PacketRecord(String kind, int entityId, Object detail) {
    }

    public record SoundCall(String key, double x, double y, double z) {
    }

    public record ParticleCall(Particle particle, boolean overrideLimiter, boolean alwaysShow,
                               double x, double y, double z) {
    }

    public record CoalescedBundle(List<Object> packets) {
    }

    public record SentDelivery(UUID playerId, Object packet) {
    }

    private final AtomicInteger entityCounter = new AtomicInteger(10_000);
    private final Map<UUID, Boolean> connectedHandles = new ConcurrentHashMap<>();
    private final Map<UUID, Boolean> writableHandles = new ConcurrentHashMap<>();
    private final Map<UUID, Long> pendingBytes = new ConcurrentHashMap<>();
    private final List<SentDelivery> deliveries = new CopyOnWriteArrayList<>();
    private final LongAdder coalesceCalls = new LongAdder();
    private final List<SoundCall> soundCalls = new CopyOnWriteArrayList<>();
    private final List<ParticleCall> particleCalls = new CopyOnWriteArrayList<>();

    public FakeConnection createHandle(UUID playerId) {
        connectedHandles.put(playerId, true);
        writableHandles.put(playerId, true);
        return new FakeConnection(playerId);
    }

    public void setWritable(UUID playerId, boolean writable) {
        writableHandles.put(playerId, writable);
    }

    public void setPendingOutboundBytes(UUID playerId, long bytes) {
        pendingBytes.put(playerId, bytes);
    }

    public void disconnectHandle(UUID playerId) {
        connectedHandles.put(playerId, false);
        writableHandles.put(playerId, false);
        pendingBytes.remove(playerId);
    }

    public List<SentDelivery> deliveries() {
        return deliveries;
    }

    public List<Object> packetsFor(UUID playerId) {
        List<Object> out = new ArrayList<>();
        for (SentDelivery d : deliveries) {
            if (d.playerId().equals(playerId)) {
                out.add(d.packet());
            }
        }
        return out;
    }

    public List<PacketRecord> flattenedPacketsFor(UUID playerId) {
        List<PacketRecord> out = new ArrayList<>();
        for (Object pkt : packetsFor(playerId)) {
            if (pkt instanceof CoalescedBundle bundle) {
                for (Object inner : bundle.packets()) {
                    if (inner instanceof PacketRecord pr) {
                        out.add(pr);
                    }
                }
            } else if (pkt instanceof PacketRecord pr) {
                out.add(pr);
            }
        }
        return out;
    }

    public List<SoundCall> soundCalls() {
        return soundCalls;
    }

    public List<ParticleCall> particleCalls() {
        return particleCalls;
    }

    public long coalesceCalls() {
        return coalesceCalls.sum();
    }

    /** Diff base ({@code previous}) of every display transform packet built, in build order; null = full state. */
    private final List<Transform> transformDiffBases = new CopyOnWriteArrayList<>();

    public List<Transform> transformDiffBases() {
        return transformDiffBases;
    }

    public void clearDeliveries() {
        deliveries.clear();
    }

    @Override
    public int protocolKey() {
        return 2111;
    }

    @Override
    public String targetVersion() {
        return "1.21.11";
    }

    @Override
    public int nextEntityId() {
        return entityCounter.incrementAndGet();
    }

    @Override
    @Nullable
    public Object resolveConnectionHandle(Player viewer) {
        return viewer == null ? null : createHandle(viewer.getUniqueId());
    }

    @Override
    public boolean isHandleConnected(@Nullable Object handle) {
        return handle instanceof FakeConnection fc && Boolean.TRUE.equals(connectedHandles.get(fc.playerId()));
    }

    @Override
    public boolean isHandleWritable(@Nullable Object handle) {
        return handle instanceof FakeConnection fc
                && Boolean.TRUE.equals(connectedHandles.get(fc.playerId()))
                && Boolean.TRUE.equals(writableHandles.getOrDefault(fc.playerId(), true));
    }

    @Override
    public long pendingOutboundBytes(@Nullable Object handle) {
        if (!(handle instanceof FakeConnection fc) || !isHandleConnected(fc)) {
            return -1L;
        }
        return pendingBytes.getOrDefault(fc.playerId(), -1L);
    }

    @Override
    public int packetCount(@Nullable List<Object> packets) {
        if (packets == null || packets.isEmpty()) {
            return 0;
        }
        int total = 0;
        for (Object p : packets) {
            if (p instanceof CoalescedBundle bundle) {
                total += bundle.packets().size();
            } else if (p != null) {
                total++;
            }
        }
        return total;
    }

    @Override
    public int estimatePacketBytes(@Nullable Object packet) {
        if (packet instanceof CoalescedBundle bundle) {
            int sum = 8;
            for (Object inner : bundle.packets()) {
                sum += estimatePacketBytes(inner);
            }
            return sum;
        }
        return packet == null ? 0 : 64;
    }

    @Override
    public void sendPacket(Player viewer, Object packet) {
        if (viewer != null && packet != null) {
            deliveries.add(new SentDelivery(viewer.getUniqueId(), packet));
        }
    }

    @Override
    public void sendPacketToHandle(@Nullable Object handle, Object packet) {
        if (handle instanceof FakeConnection fc && packet != null && isHandleConnected(fc)) {
            deliveries.add(new SentDelivery(fc.playerId(), packet));
        }
    }

    @Override
    public List<Object> coalesce(List<Object> packets) {
        return coalesceBounded(packets, MAX_BUNDLE_PACKETS);
    }

    @Override
    public List<Object> coalesceBounded(List<Object> packets, int maxPacketsPerBundle) {
        coalesceCalls.increment();
        if (packets == null || packets.isEmpty()) {
            return List.of();
        }
        if (packets.size() == 1) {
            return List.of(packets.get(0));
        }
        int limit = Math.max(1, Math.min(MAX_BUNDLE_PACKETS, maxPacketsPerBundle));
        List<Object> flat = new ArrayList<>(packets.size());
        for (Object p : packets) {
            if (p instanceof CoalescedBundle bundle) {
                flat.addAll(bundle.packets());
            } else if (p != null) {
                flat.add(p);
            }
        }
        if (flat.size() <= 1) {
            return flat;
        }
        List<Object> bundles = new ArrayList<>();
        for (int i = 0; i < flat.size(); i += limit) {
            int end = Math.min(flat.size(), i + limit);
            bundles.add(new CoalescedBundle(List.copyOf(flat.subList(i, end))));
        }
        return bundles;
    }

    @Override
    public Object createAddEntityPacket(int entityId, UUID entityUuid, VirtualEntityType type,
                                        double x, double y, double z, float yaw, float pitch) {
        return new PacketRecord("ADD_ENTITY", entityId, type);
    }

    @Override
    public Object createPositionSyncPacket(int entityId, double x, double y, double z, float yaw, float pitch) {
        return new PacketRecord("POS_SYNC", entityId, x + "," + y + "," + z);
    }

    @Override
    public Object createRelativeMovePacket(int entityId, short dx, short dy, short dz,
                                           byte yawByte, byte pitchByte, boolean hasPos, boolean hasRot) {
        return new PacketRecord("REL_MOVE", entityId, dx + "," + dy + "," + dz);
    }

    @Override
    public Object createRemoveEntitiesPacket(int[] entityIds) {
        return new PacketRecord("REMOVE", entityIds.length > 0 ? entityIds[0] : -1, entityIds);
    }

    @Override
    public Object createEntityMotionPacket(int entityId, double vx, double vy, double vz) {
        return new PacketRecord("MOTION", entityId, vx + "," + vy + "," + vz);
    }

    @Override
    public List<Object> createArmorStandSpawnPackets(int entityId, UUID uuid, EntityPosition pos, ArmorStandState state) {
        return List.of(
                new PacketRecord("SPAWN_AS", entityId, pos),
                new PacketRecord("META_AS", entityId, state)
        );
    }

    @Override
    public List<Object> createArmorStandMetadataPackets(int entityId, ArmorStandState state) {
        return List.of(new PacketRecord("META_AS", entityId, state));
    }

    @Override
    public Object createArmorStandScalePacket(int entityId, double scale) {
        return new PacketRecord("SCALE_AS", entityId, scale);
    }

    @Override
    public Object createEquipmentPacket(int entityId, Map<EquipmentSlot, ItemStack> equipment) {
        return new PacketRecord("EQUIP_AS", entityId, equipment.size());
    }

    @Override
    public Object createPassengersPacket(int entityId, int[] passengerIds) {
        return new PacketRecord("PASSENGERS", entityId, passengerIds);
    }

    @Override
    public List<Object> createDisplaySpawnPackets(int entityId, UUID uuid, VirtualEntityType type, EntityPosition pos,
                                                  Transform transform, DisplayAppearance appearance,
                                                  @Nullable TextAppearance text, @Nullable Material blockMaterial,
                                                  @Nullable String blockData, @Nullable ItemStack item,
                                                  int itemDisplayContext, int teleportDuration) {
        return List.of(
                new PacketRecord("SPAWN_DISPLAY", entityId, type),
                new PacketRecord("META_DISPLAY", entityId, transform)
        );
    }

    @Override
    @Nullable
    public Object createDisplayTransformPacket(int entityId, @Nullable Transform previous,
                                               Transform next, boolean startInterpolation) {
        transformDiffBases.add(previous);
        return new PacketRecord("TRANSFORM_DISPLAY", entityId, next);
    }

    @Override
    public Object createDisplayAppearancePacket(int entityId, DisplayAppearance appearance, int interpolationDuration) {
        return new PacketRecord("APPEARANCE_DISPLAY", entityId, appearance);
    }

    @Override
    public Object createDisplayTextPacket(int entityId, TextAppearance text) {
        return new PacketRecord("TEXT_DISPLAY", entityId, text);
    }

    @Override
    @Nullable
    public Object createDisplayContentPacket(int entityId, VirtualEntityType type, @Nullable Material blockMaterial,
                                             @Nullable String blockData, @Nullable ItemStack item,
                                             int itemDisplayContext) {
        if (type == VirtualEntityType.TEXT_DISPLAY) {
            return null;
        }
        return new PacketRecord("CONTENT_DISPLAY", entityId,
                type == VirtualEntityType.BLOCK_DISPLAY ? (blockData != null ? blockData : blockMaterial) : item);
    }

    @Override
    public Object createDisplayTeleportDurationPacket(int entityId, int teleportDuration) {
        return new PacketRecord("TELEPORT_DISPLAY", entityId, teleportDuration);
    }

    @Override
    public List<Object> createItemEntitySpawnPackets(int entityId, UUID uuid, EntityPosition pos,
                                                     ItemStack item, boolean gravity) {
        return List.of(
                new PacketRecord("SPAWN_ITEM", entityId, pos),
                new PacketRecord("META_ITEM", entityId, gravity)
        );
    }

    @Override
    public Object createItemEntityMetadataPacket(int entityId, ItemStack item, boolean gravity) {
        return new PacketRecord("META_ITEM", entityId, gravity);
    }

    @Override
    @Nullable
    public Object createSoundPacket(Sound sound, SoundCategory category,
                                    double x, double y, double z,
                                    float volume, float pitch, long seed) {
        return new PacketRecord("SOUND", -1, category.name());
    }

    @Override
    @Nullable
    public Object createSoundPacketByKey(String soundKey, SoundCategory category,
                                         double x, double y, double z,
                                         float volume, float pitch, long seed) {
        soundCalls.add(new SoundCall(soundKey, x, y, z));
        return new PacketRecord("SOUND_KEY", -1, soundKey);
    }

    @Override
    @Nullable
    public Object createParticlePacket(Particle particle, @Nullable Object data,
                                       boolean overrideLimiter, boolean alwaysShow,
                                       double x, double y, double z,
                                       float dx, float dy, float dz,
                                       float speed, int count) {
        particleCalls.add(new ParticleCall(particle, overrideLimiter, alwaysShow, x, y, z));
        return new PacketRecord("PARTICLE", -1, particle.name());
    }

    @Override
    public Object createActionBarPacket(Component text) {
        return new PacketRecord("ACTION_BAR", -1, text);
    }

    @Override
    public List<Object> createTitlePackets(Title title) {
        return title == null ? List.of() : List.of(new PacketRecord("TITLE", -1, title.title()));
    }

    @Override
    public Object createClearTitlePacket(boolean resetTimes) {
        return new PacketRecord("CLEAR_TITLE", -1, resetTimes);
    }

    @Override
    public Object createBossBarPacket(BossBarPatch patch) {
        return patch == null ? null : new PacketRecord("BOSS_BAR", -1, patch.operation());
    }

    @Override
    public Object createScreenTintPacket(double centerX, double centerZ, int intensity) {
        return new PacketRecord("SCREEN_TINT", -1, intensity);
    }

    @Override
    public Object createBorderRevertPacket(World world) {
        return new PacketRecord("BORDER_REVERT", -1, world == null ? "null" : world.getName());
    }

    @Override
    public Object createFakeBlockPacket(int x, int y, int z, Material material, @Nullable String blockData) {
        return new PacketRecord("FAKE_BLOCK", -1, material.name());
    }

    @Override
    public Object createHeadRotationPacket(int entityId, float yaw) {
        return new PacketRecord("HEAD_ROT", entityId, yaw);
    }

    @Override
    public Object createChunkRenderDistancePacket(int viewDistance) {
        return new PacketRecord("RENDER_DIST", -1, viewDistance);
    }

    @Override
    public Object createSimulationDistancePacket(int simulationDistance) {
        return new PacketRecord("SIM_DIST", -1, simulationDistance);
    }

    @Override
    public byte @Nullable [] serializeItemToNamedRootNbt(ItemStack item) {
        return item == null ? null : new byte[]{1, 2, 3};
    }
}
