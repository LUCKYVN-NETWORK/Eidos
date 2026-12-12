package me.stella.eidos.nms.common.compose;

import me.stella.eidos.nms.common.contract.EntityPackets;
import me.stella.eidos.nms.common.contract.MetaField;
import me.stella.eidos.nms.common.contract.MetadataWriter;
import me.stella.eidos.runtime.entity.VirtualEntityType;
import me.stella.eidos.runtime.model.ArmorStandState;
import me.stella.eidos.runtime.model.DisplayAppearance;
import me.stella.eidos.runtime.model.EntityPosition;
import me.stella.eidos.runtime.model.TextAppearance;
import me.stella.eidos.runtime.model.Transform;
import org.bukkit.Material;
import org.bukkit.inventory.ItemStack;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/**
 * Version-neutral entity packet sequences: which packets a spawn or update consists of, in what order,
 * and which metadata fields are written. Fields equal to the client default are omitted on spawn, and
 * unchanged transform components are omitted on update.
 */
public final class EntityPacketComposer {

    private static final double SCALE_EPSILON = 1.0E-6;
    private static final byte FLAG_INVISIBLE = 0x20;
    private static final byte FLAG_GLOWING = 0x40;

    private final EntityPackets packets;

    public EntityPacketComposer(EntityPackets packets) {
        this.packets = Objects.requireNonNull(packets, "packets");
    }

    public List<Object> armorStandSpawn(int entityId, UUID uuid, EntityPosition pos, ArmorStandState state) {
        List<Object> out = new ArrayList<>(5);
        out.add(packets.addEntity(entityId, uuid, VirtualEntityType.ARMOR_STAND,
                pos.x(), pos.y(), pos.z(), pos.yaw(), pos.pitch()));
        out.add(armorStandData(entityId, state));
        appendArmorStandExtras(out, entityId, state);
        return out;
    }

    public List<Object> armorStandMetadata(int entityId, ArmorStandState state) {
        List<Object> out = new ArrayList<>(4);
        out.add(armorStandData(entityId, state));
        appendArmorStandExtras(out, entityId, state);
        return out;
    }

    private void appendArmorStandExtras(List<Object> out, int entityId, ArmorStandState state) {
        if (Math.abs(state.scale() - 1.0d) > SCALE_EPSILON) {
            out.add(packets.scaleAttribute(entityId, state.scale()));
        }
        int[] passengers = state.passengers();
        if (passengers.length > 0) {
            out.add(packets.passengers(entityId, passengers));
        }
        if (!state.equipment().isEmpty()) {
            out.add(packets.equipment(entityId, state.equipment()));
        }
    }

    private Object armorStandData(int entityId, ArmorStandState state) {
        byte standFlags = 0;
        if (state.small()) standFlags |= 0x01;
        if (state.arms()) standFlags |= 0x04;
        if (state.noBasePlate()) standFlags |= 0x08;
        if (state.marker()) standFlags |= 0x10;
        return packets.metadata(entityId, 11)
                .putByte(MetaField.ENTITY_FLAGS, state.invisible() ? FLAG_INVISIBLE : 0)
                .putOptionalComponent(MetaField.CUSTOM_NAME, state.customName())
                .putBoolean(MetaField.CUSTOM_NAME_VISIBLE, state.customNameVisible())
                .putBoolean(MetaField.NO_GRAVITY, state.noGravity())
                .putByte(MetaField.ARMOR_STAND_FLAGS, standFlags)
                .putRotations(MetaField.ARMOR_STAND_HEAD_POSE, state.headPose())
                .putRotations(MetaField.ARMOR_STAND_BODY_POSE, state.bodyPose())
                .putRotations(MetaField.ARMOR_STAND_LEFT_ARM_POSE, state.leftArmPose())
                .putRotations(MetaField.ARMOR_STAND_RIGHT_ARM_POSE, state.rightArmPose())
                .putRotations(MetaField.ARMOR_STAND_LEFT_LEG_POSE, state.leftLegPose())
                .putRotations(MetaField.ARMOR_STAND_RIGHT_LEG_POSE, state.rightLegPose())
                .build();
    }

    public List<Object> displaySpawn(int entityId, UUID uuid, VirtualEntityType type, EntityPosition pos,
                                     Transform transform, DisplayAppearance appearance,
                                     @Nullable TextAppearance text, @Nullable Material blockMaterial,
                                     @Nullable String blockData, @Nullable ItemStack item,
                                     int itemDisplayContext, int teleportDuration) {
        List<Object> out = new ArrayList<>(3);
        out.add(packets.addEntity(entityId, uuid, type, pos.x(), pos.y(), pos.z(), pos.yaw(), pos.pitch()));
        if (pos.yaw() != 0.0f || pos.pitch() != 0.0f) {
            out.add(packets.positionSync(entityId, pos.x(), pos.y(), pos.z(), pos.yaw(), pos.pitch()));
        }

        MetadataWriter data = packets.metadata(entityId, 13);
        if (appearance.width() > 0.0f) {
            data.putFloat(MetaField.DISPLAY_WIDTH, appearance.width());
        }
        if (appearance.height() > 0.0f) {
            data.putFloat(MetaField.DISPLAY_HEIGHT, appearance.height());
        }
        if (teleportDuration > 0) {
            data.putInt(MetaField.DISPLAY_POS_ROT_DURATION, teleportDuration);
        }
        if (transform.interpolationDuration() > 0) {
            data.putInt(MetaField.DISPLAY_INTERPOLATION_DURATION, transform.interpolationDuration());
        }
        if (transform.hasNonDefaultTranslation()) {
            data.putVector3(MetaField.DISPLAY_TRANSLATION, transform.tx(), transform.ty(), transform.tz());
        }
        if (transform.hasNonDefaultScale()) {
            data.putVector3(MetaField.DISPLAY_SCALE, transform.sx(), transform.sy(), transform.sz());
        }
        if (transform.hasNonDefaultLeftRotation()) {
            data.putQuaternion(MetaField.DISPLAY_LEFT_ROTATION,
                    transform.lrx(), transform.lry(), transform.lrz(), transform.lrw());
        }
        if (transform.hasNonDefaultRightRotation()) {
            data.putQuaternion(MetaField.DISPLAY_RIGHT_ROTATION,
                    transform.rrx(), transform.rry(), transform.rrz(), transform.rrw());
        }
        if (appearance.billboard() != DisplayAppearance.Billboard.FIXED) {
            data.putByte(MetaField.DISPLAY_BILLBOARD, appearance.billboard().id());
        }
        int brightness = appearance.packedBrightness();
        if (brightness != -1) {
            data.putInt(MetaField.DISPLAY_BRIGHTNESS, brightness);
        }
        if (appearance.glowing()) {
            data.putByte(MetaField.ENTITY_FLAGS, FLAG_GLOWING);
        }
        if (appearance.glowColorRgb() != -1) {
            data.putInt(MetaField.DISPLAY_GLOW_COLOR, appearance.glowColorRgb());
        }
        if (appearance.shadowRadius() != 0.0f) {
            data.putFloat(MetaField.DISPLAY_SHADOW_RADIUS, appearance.shadowRadius());
        }
        if (appearance.shadowStrength() != 1.0f) {
            data.putFloat(MetaField.DISPLAY_SHADOW_STRENGTH, appearance.shadowStrength());
        }
        if (appearance.viewRange() != 1.0f) {
            data.putFloat(MetaField.DISPLAY_VIEW_RANGE, appearance.viewRange());
        }

        if (type == VirtualEntityType.TEXT_DISPLAY && text != null) {
            writeText(data, text);
        } else if (type == VirtualEntityType.BLOCK_DISPLAY) {
            data.putBlockState(MetaField.BLOCK_DISPLAY_STATE, blockMaterial, blockData);
        } else if (type == VirtualEntityType.ITEM_DISPLAY) {
            if (item != null) {
                data.putItem(MetaField.ITEM_DISPLAY_STACK, item);
            }
            data.putDisplayContext(MetaField.ITEM_DISPLAY_CONTEXT, itemDisplayContext);
        }
        out.add(data.build());
        return out;
    }

    /**
     * Returns {@code null} when {@code next} changes nothing relative to {@code previous} and no
     * interpolation restart was requested.
     */
    @Nullable
    public Object displayTransform(int entityId, @Nullable Transform previous, Transform next,
                                   boolean startInterpolation) {
        MetadataWriter data = packets.metadata(entityId, 6);
        if (startInterpolation) {
            data.putInt(MetaField.DISPLAY_INTERPOLATION_START, 0);
        }
        if (previous == null || previous.interpolationDuration() != next.interpolationDuration()) {
            data.putInt(MetaField.DISPLAY_INTERPOLATION_DURATION, next.interpolationDuration());
        }
        if (previous == null || !next.sameTranslation(previous)) {
            data.putVector3(MetaField.DISPLAY_TRANSLATION, next.tx(), next.ty(), next.tz());
        }
        if (previous == null || !next.sameScale(previous)) {
            data.putVector3(MetaField.DISPLAY_SCALE, next.sx(), next.sy(), next.sz());
        }
        if (previous == null || !next.sameLeftRotation(previous)) {
            data.putQuaternion(MetaField.DISPLAY_LEFT_ROTATION, next.lrx(), next.lry(), next.lrz(), next.lrw());
        }
        if (previous == null || !next.sameRightRotation(previous)) {
            data.putQuaternion(MetaField.DISPLAY_RIGHT_ROTATION, next.rrx(), next.rry(), next.rrz(), next.rrw());
        }
        return data.isEmpty() ? null : data.build();
    }

    public Object displayAppearance(int entityId, DisplayAppearance appearance, int interpolationDuration) {
        MetadataWriter data = packets.metadata(entityId, 9);
        if (interpolationDuration > 0) {
            data.putInt(MetaField.DISPLAY_INTERPOLATION_START, 0);
        }
        return data
                .putInt(MetaField.DISPLAY_INTERPOLATION_DURATION, Math.max(0, interpolationDuration))
                .putByte(MetaField.DISPLAY_BILLBOARD, appearance.billboard().id())
                .putInt(MetaField.DISPLAY_BRIGHTNESS, appearance.packedBrightness())
                .putByte(MetaField.ENTITY_FLAGS, appearance.glowing() ? FLAG_GLOWING : 0)
                .putInt(MetaField.DISPLAY_GLOW_COLOR, appearance.glowColorRgb())
                .putFloat(MetaField.DISPLAY_SHADOW_RADIUS, appearance.shadowRadius())
                .putFloat(MetaField.DISPLAY_SHADOW_STRENGTH, appearance.shadowStrength())
                .putFloat(MetaField.DISPLAY_VIEW_RANGE, appearance.viewRange())
                .build();
    }

    public Object displayText(int entityId, TextAppearance text) {
        return writeText(packets.metadata(entityId, 5), text).build();
    }

    /**
     * Content update for a block or item display. A block display with no block resolves to air so a cleared block
     * replaces the old one on the client; an item display with no stack writes an empty one. Returns {@code null}
     * for text displays, whose content goes through {@link #displayText}.
     */
    @Nullable
    public Object displayContent(int entityId, VirtualEntityType type, @Nullable Material blockMaterial,
                                @Nullable String blockData, @Nullable ItemStack item, int itemDisplayContext) {
        if (type == VirtualEntityType.BLOCK_DISPLAY) {
            return packets.metadata(entityId, 1)
                    .putBlockState(MetaField.BLOCK_DISPLAY_STATE, blockMaterial != null ? blockMaterial : Material.AIR,
                            blockData)
                    .build();
        }
        if (type == VirtualEntityType.ITEM_DISPLAY) {
            return packets.metadata(entityId, 2)
                    .putItem(MetaField.ITEM_DISPLAY_STACK, item)
                    .putDisplayContext(MetaField.ITEM_DISPLAY_CONTEXT, itemDisplayContext)
                    .build();
        }
        return null;
    }

    public Object displayTeleportDuration(int entityId, int teleportDuration) {
        return packets.metadata(entityId, 1)
                .putInt(MetaField.DISPLAY_POS_ROT_DURATION, Math.max(0, teleportDuration))
                .build();
    }

    private static MetadataWriter writeText(MetadataWriter data, TextAppearance text) {
        return data
                .putComponent(MetaField.TEXT_DISPLAY_TEXT, text.text())
                .putInt(MetaField.TEXT_DISPLAY_LINE_WIDTH, text.lineWidth())
                .putInt(MetaField.TEXT_DISPLAY_BACKGROUND, text.backgroundArgb())
                .putByte(MetaField.TEXT_DISPLAY_OPACITY, text.opacity())
                .putByte(MetaField.TEXT_DISPLAY_STYLE, text.styleFlags());
    }

    public List<Object> itemEntitySpawn(int entityId, UUID uuid, EntityPosition pos, ItemStack item, boolean gravity) {
        List<Object> out = new ArrayList<>(3);
        out.add(packets.addEntity(entityId, uuid, VirtualEntityType.ITEM,
                pos.x(), pos.y(), pos.z(), pos.yaw(), pos.pitch()));
        out.add(itemEntityMetadata(entityId, item, gravity));
        out.add(packets.motion(entityId, 0.0d, 0.0d, 0.0d));
        return out;
    }

    public Object itemEntityMetadata(int entityId, ItemStack item, boolean gravity) {
        return packets.metadata(entityId, 2)
                .putItem(MetaField.ITEM_ENTITY_STACK, item)
                .putBoolean(MetaField.NO_GRAVITY, !gravity)
                .build();
    }
}
