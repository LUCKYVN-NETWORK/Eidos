package me.stella.eidos.nms.common.contract;

/**
 * Entity metadata fields Eidos writes, named by meaning rather than by NMS accessor.
 * <p>
 * Each version binds every field to its own {@code EntityDataAccessor} once, at bridge construction,
 * into an array indexed by {@link #ordinal()}. A field a version cannot bind is reported by
 * {@link VersionBindings#missingBindings()} so the bridge fails at enable time with the full list
 * instead of failing on first use.
 */
public enum MetaField {
    ENTITY_FLAGS(MetaType.BYTE),
    CUSTOM_NAME(MetaType.OPTIONAL_COMPONENT),
    CUSTOM_NAME_VISIBLE(MetaType.BOOLEAN),
    NO_GRAVITY(MetaType.BOOLEAN),

    ARMOR_STAND_FLAGS(MetaType.BYTE),
    ARMOR_STAND_HEAD_POSE(MetaType.ROTATIONS),
    ARMOR_STAND_BODY_POSE(MetaType.ROTATIONS),
    ARMOR_STAND_LEFT_ARM_POSE(MetaType.ROTATIONS),
    ARMOR_STAND_RIGHT_ARM_POSE(MetaType.ROTATIONS),
    ARMOR_STAND_LEFT_LEG_POSE(MetaType.ROTATIONS),
    ARMOR_STAND_RIGHT_LEG_POSE(MetaType.ROTATIONS),

    DISPLAY_INTERPOLATION_START(MetaType.INT),
    DISPLAY_INTERPOLATION_DURATION(MetaType.INT),
    DISPLAY_POS_ROT_DURATION(MetaType.INT),
    DISPLAY_TRANSLATION(MetaType.VECTOR3),
    DISPLAY_SCALE(MetaType.VECTOR3),
    DISPLAY_LEFT_ROTATION(MetaType.QUATERNION),
    DISPLAY_RIGHT_ROTATION(MetaType.QUATERNION),
    DISPLAY_BILLBOARD(MetaType.BYTE),
    DISPLAY_BRIGHTNESS(MetaType.INT),
    DISPLAY_VIEW_RANGE(MetaType.FLOAT),
    DISPLAY_SHADOW_RADIUS(MetaType.FLOAT),
    DISPLAY_SHADOW_STRENGTH(MetaType.FLOAT),
    DISPLAY_WIDTH(MetaType.FLOAT),
    DISPLAY_HEIGHT(MetaType.FLOAT),
    DISPLAY_GLOW_COLOR(MetaType.INT),

    BLOCK_DISPLAY_STATE(MetaType.BLOCK_STATE),
    ITEM_DISPLAY_STACK(MetaType.ITEM),
    ITEM_DISPLAY_CONTEXT(MetaType.DISPLAY_CONTEXT),

    TEXT_DISPLAY_TEXT(MetaType.COMPONENT),
    TEXT_DISPLAY_LINE_WIDTH(MetaType.INT),
    TEXT_DISPLAY_BACKGROUND(MetaType.INT),
    TEXT_DISPLAY_OPACITY(MetaType.BYTE),
    TEXT_DISPLAY_STYLE(MetaType.BYTE),

    ITEM_ENTITY_STACK(MetaType.ITEM);

    private static final MetaField[] VALUES = values();

    private final MetaType type;

    MetaField(MetaType type) {
        this.type = type;
    }

    public MetaType type() {
        return type;
    }

    /**
     * Throws when a writer method of the wrong value type is used for this field.
     */
    public MetaField require(MetaType expected) {
        if (type != expected) {
            throw new IllegalArgumentException(name() + " holds " + type + ", not " + expected);
        }
        return this;
    }

    public static int count() {
        return VALUES.length;
    }

    public static MetaField byOrdinal(int ordinal) {
        return VALUES[ordinal];
    }
}
