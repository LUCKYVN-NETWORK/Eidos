package me.stella.eidos.nms.common.testsupport;

import me.stella.eidos.effects.hud.BossBarPatch;
import me.stella.eidos.nms.common.contract.BundleCodec;
import me.stella.eidos.nms.common.contract.EntityPackets;
import me.stella.eidos.nms.common.contract.HudPackets;
import me.stella.eidos.nms.common.contract.MetaField;
import me.stella.eidos.nms.common.contract.MetaType;
import me.stella.eidos.nms.common.contract.MetadataWriter;
import me.stella.eidos.nms.common.contract.PacketKind;
import me.stella.eidos.runtime.entity.VirtualEntityType;
import net.kyori.adventure.text.Component;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Version-free stand-in for a version module's facets: every packet is a plain record describing the
 * call, so composer output can be asserted offline without a server.
 */
public final class RecordingPackets implements EntityPackets, BundleCodec, HudPackets {

    /** A single non-metadata packet: its kind, entity id (or -1), and arguments. */
    public record Pkt(String kind, int entityId, List<Object> args) {
        public static Pkt of(String kind, int entityId, Object... args) {
            return new Pkt(kind, entityId, List.of(args));
        }
    }

    public record Entry(MetaField field, Object value) {
    }

    public record Meta(int entityId, List<Entry> entries) {
        public List<MetaField> fields() {
            return entries.stream().map(Entry::field).toList();
        }

        public Object value(MetaField field) {
            return entries.stream().filter(e -> e.field() == field).findFirst()
                    .map(Entry::value).orElseThrow(() -> new AssertionError(field + " not written"));
        }
    }

    public record Bundle(List<Object> packets) {
    }

    private final AtomicInteger ids = new AtomicInteger(1000);
    public int bundlesBuilt;

    // ------------------------------------------------------------------ EntityPackets

    @Override
    public int nextEntityId() {
        return ids.incrementAndGet();
    }

    @Override
    public Object addEntity(int entityId, UUID uuid, VirtualEntityType type, double x, double y, double z,
                            float yaw, float pitch) {
        return Pkt.of("add", entityId, type, x, y, z, yaw, pitch);
    }

    @Override
    public Object positionSync(int entityId, double x, double y, double z, float yaw, float pitch) {
        return Pkt.of("sync", entityId, x, y, z, yaw, pitch);
    }

    @Override
    public Object relativeMove(int entityId, short dx, short dy, short dz, byte yawByte, byte pitchByte,
                               boolean hasPos, boolean hasRot) {
        return Pkt.of("move", entityId, dx, dy, dz, yawByte, pitchByte, hasPos, hasRot);
    }

    @Override
    public Object headRotation(int entityId, float yaw) {
        return Pkt.of("head", entityId, yaw);
    }

    @Override
    public Object removeEntities(int[] entityIds) {
        return Pkt.of("remove", -1, Arrays.toString(entityIds));
    }

    @Override
    public Object motion(int entityId, double vx, double vy, double vz) {
        return Pkt.of("motion", entityId, vx, vy, vz);
    }

    @Override
    public Object passengers(int entityId, int[] passengerIds) {
        return Pkt.of("passengers", entityId, Arrays.toString(passengerIds));
    }

    @Override
    public Object equipment(int entityId, Map<EquipmentSlot, ItemStack> equipment) {
        return Pkt.of("equipment", entityId, equipment.keySet());
    }

    @Override
    public Object scaleAttribute(int entityId, double scale) {
        return Pkt.of("scale", entityId, scale);
    }

    @Override
    public MetadataWriter metadata(int entityId, int expectedFields) {
        return new Writer(entityId);
    }

    private static final class Writer implements MetadataWriter {
        private final int entityId;
        private final List<Entry> entries = new ArrayList<>();

        private Writer(int entityId) {
            this.entityId = entityId;
        }

        private MetadataWriter put(MetaField field, MetaType type, Object value) {
            entries.add(new Entry(field.require(type), value));
            return this;
        }

        @Override
        public MetadataWriter putByte(MetaField field, byte value) {
            return put(field, MetaType.BYTE, value);
        }

        @Override
        public MetadataWriter putInt(MetaField field, int value) {
            return put(field, MetaType.INT, value);
        }

        @Override
        public MetadataWriter putFloat(MetaField field, float value) {
            return put(field, MetaType.FLOAT, value);
        }

        @Override
        public MetadataWriter putBoolean(MetaField field, boolean value) {
            return put(field, MetaType.BOOLEAN, value);
        }

        @Override
        public MetadataWriter putVector3(MetaField field, float x, float y, float z) {
            return put(field, MetaType.VECTOR3, List.of(x, y, z));
        }

        @Override
        public MetadataWriter putQuaternion(MetaField field, float x, float y, float z, float w) {
            return put(field, MetaType.QUATERNION, List.of(x, y, z, w));
        }

        @Override
        public MetadataWriter putRotations(MetaField field, float[] degrees) {
            return put(field, MetaType.ROTATIONS, List.of(degrees[0], degrees[1], degrees[2]));
        }

        @Override
        public MetadataWriter putComponent(MetaField field, Component value) {
            return put(field, MetaType.COMPONENT, value);
        }

        @Override
        public MetadataWriter putOptionalComponent(MetaField field, @Nullable Component value) {
            return put(field, MetaType.OPTIONAL_COMPONENT, value == null ? "absent" : value);
        }

        @Override
        public MetadataWriter putItem(MetaField field, @Nullable ItemStack item) {
            return put(field, MetaType.ITEM, item == null ? "empty" : item);
        }

        @Override
        public MetadataWriter putBlockState(MetaField field, @Nullable Material material, @Nullable String blockData) {
            if (material == null && (blockData == null || blockData.isBlank())) {
                field.require(MetaType.BLOCK_STATE);
                return this;
            }
            return put(field, MetaType.BLOCK_STATE, blockData != null ? blockData : material);
        }

        @Override
        public MetadataWriter putDisplayContext(MetaField field, int contextId) {
            return put(field, MetaType.DISPLAY_CONTEXT, contextId);
        }

        @Override
        public boolean isEmpty() {
            return entries.isEmpty();
        }

        @Override
        public Object build() {
            return new Meta(entityId, List.copyOf(entries));
        }
    }

    // ------------------------------------------------------------------ BundleCodec

    @Override
    public Object bundle(List<Object> packets) {
        bundlesBuilt++;
        return new Bundle(packets);
    }

    @Override
    @Nullable
    public Iterable<?> unbundle(Object packet) {
        return packet instanceof Bundle b ? b.packets() : null;
    }

    @Override
    public PacketKind kind(Object packet) {
        if (packet instanceof Bundle) {
            return PacketKind.BUNDLE;
        }
        if (packet instanceof Meta) {
            return PacketKind.METADATA;
        }
        if (packet instanceof Pkt p) {
            return switch (p.kind()) {
                case "add" -> PacketKind.ADD_ENTITY;
                case "sync" -> PacketKind.POSITION_SYNC;
                case "move" -> PacketKind.RELATIVE_MOVE;
                case "head" -> PacketKind.HEAD_ROTATION;
                case "remove" -> PacketKind.REMOVE_ENTITIES;
                case "motion" -> PacketKind.MOTION;
                default -> PacketKind.OTHER;
            };
        }
        return PacketKind.OTHER;
    }

    @Override
    public int metadataFieldCount(Object packet) {
        return packet instanceof Meta m ? m.entries().size() : 0;
    }

    // ------------------------------------------------------------------ HudPackets

    @Override
    public Object actionBar(Component text) {
        return Pkt.of("actionBar", -1, text);
    }

    @Override
    public Object titleTimes(int fadeInTicks, int stayTicks, int fadeOutTicks) {
        return Pkt.of("titleTimes", -1, fadeInTicks, stayTicks, fadeOutTicks);
    }

    @Override
    public Object subtitle(Component text) {
        return Pkt.of("subtitle", -1, text);
    }

    @Override
    public Object title(Component text) {
        return Pkt.of("title", -1, text);
    }

    @Override
    public Object clearTitles(boolean resetTimes) {
        return Pkt.of("clearTitles", -1, resetTimes);
    }

    @Override
    public Object bossBar(BossBarPatch patch) {
        return Pkt.of("bossBar", -1, patch.operation());
    }

    @Override
    public Object initializeBorder(double centerX, double centerZ, double size, int warningBlocks, int warningTime) {
        return Pkt.of("border", -1, centerX, centerZ, size, warningBlocks, warningTime);
    }

    @Override
    @Nullable
    public Object restoreBorder(World world) {
        return Pkt.of("borderRestore", -1);
    }
}
