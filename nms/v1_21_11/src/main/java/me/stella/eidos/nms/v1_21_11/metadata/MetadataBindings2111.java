package me.stella.eidos.nms.v1_21_11.metadata;

import me.stella.eidos.nms.common.contract.MetaField;
import net.minecraft.network.syncher.EntityDataAccessor;
import net.minecraft.world.entity.Display;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.decoration.ArmorStand;
import net.minecraft.world.entity.item.ItemEntity;
import org.jetbrains.annotations.Nullable;

import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;

/**
 * Binds every {@link MetaField} to its 1.21.11 {@code EntityDataAccessor} once, into an array indexed by
 * ordinal. A field that cannot be bound is recorded in {@link #missing()} instead of failing class
 * initialization, so one renamed accessor is reported at enable time alongside any others.
 */
public final class MetadataBindings2111 {

    private record Source(Class<?> owner, String name) {
    }

    private static final EntityDataAccessor<?>[] BY_FIELD = new EntityDataAccessor<?>[MetaField.count()];
    private static final List<String> MISSING;

    static {
        Map<MetaField, Source> sources = new EnumMap<>(MetaField.class);
        sources.put(MetaField.ENTITY_FLAGS, new Source(Entity.class, "DATA_SHARED_FLAGS_ID"));
        sources.put(MetaField.CUSTOM_NAME, new Source(Entity.class, "DATA_CUSTOM_NAME"));
        sources.put(MetaField.CUSTOM_NAME_VISIBLE, new Source(Entity.class, "DATA_CUSTOM_NAME_VISIBLE"));
        sources.put(MetaField.NO_GRAVITY, new Source(Entity.class, "DATA_NO_GRAVITY"));

        sources.put(MetaField.ARMOR_STAND_FLAGS, new Source(ArmorStand.class, "DATA_CLIENT_FLAGS"));
        sources.put(MetaField.ARMOR_STAND_HEAD_POSE, new Source(ArmorStand.class, "DATA_HEAD_POSE"));
        sources.put(MetaField.ARMOR_STAND_BODY_POSE, new Source(ArmorStand.class, "DATA_BODY_POSE"));
        sources.put(MetaField.ARMOR_STAND_LEFT_ARM_POSE, new Source(ArmorStand.class, "DATA_LEFT_ARM_POSE"));
        sources.put(MetaField.ARMOR_STAND_RIGHT_ARM_POSE, new Source(ArmorStand.class, "DATA_RIGHT_ARM_POSE"));
        sources.put(MetaField.ARMOR_STAND_LEFT_LEG_POSE, new Source(ArmorStand.class, "DATA_LEFT_LEG_POSE"));
        sources.put(MetaField.ARMOR_STAND_RIGHT_LEG_POSE, new Source(ArmorStand.class, "DATA_RIGHT_LEG_POSE"));

        sources.put(MetaField.DISPLAY_INTERPOLATION_START,
                new Source(Display.class, "DATA_TRANSFORMATION_INTERPOLATION_START_DELTA_TICKS_ID"));
        sources.put(MetaField.DISPLAY_INTERPOLATION_DURATION,
                new Source(Display.class, "DATA_TRANSFORMATION_INTERPOLATION_DURATION_ID"));
        sources.put(MetaField.DISPLAY_POS_ROT_DURATION, new Source(Display.class, "DATA_POS_ROT_INTERPOLATION_DURATION_ID"));
        sources.put(MetaField.DISPLAY_TRANSLATION, new Source(Display.class, "DATA_TRANSLATION_ID"));
        sources.put(MetaField.DISPLAY_SCALE, new Source(Display.class, "DATA_SCALE_ID"));
        sources.put(MetaField.DISPLAY_LEFT_ROTATION, new Source(Display.class, "DATA_LEFT_ROTATION_ID"));
        sources.put(MetaField.DISPLAY_RIGHT_ROTATION, new Source(Display.class, "DATA_RIGHT_ROTATION_ID"));
        sources.put(MetaField.DISPLAY_BILLBOARD, new Source(Display.class, "DATA_BILLBOARD_RENDER_CONSTRAINTS_ID"));
        sources.put(MetaField.DISPLAY_BRIGHTNESS, new Source(Display.class, "DATA_BRIGHTNESS_OVERRIDE_ID"));
        sources.put(MetaField.DISPLAY_VIEW_RANGE, new Source(Display.class, "DATA_VIEW_RANGE_ID"));
        sources.put(MetaField.DISPLAY_SHADOW_RADIUS, new Source(Display.class, "DATA_SHADOW_RADIUS_ID"));
        sources.put(MetaField.DISPLAY_SHADOW_STRENGTH, new Source(Display.class, "DATA_SHADOW_STRENGTH_ID"));
        sources.put(MetaField.DISPLAY_WIDTH, new Source(Display.class, "DATA_WIDTH_ID"));
        sources.put(MetaField.DISPLAY_HEIGHT, new Source(Display.class, "DATA_HEIGHT_ID"));
        sources.put(MetaField.DISPLAY_GLOW_COLOR, new Source(Display.class, "DATA_GLOW_COLOR_OVERRIDE_ID"));

        sources.put(MetaField.BLOCK_DISPLAY_STATE, new Source(Display.BlockDisplay.class, "DATA_BLOCK_STATE_ID"));
        sources.put(MetaField.ITEM_DISPLAY_STACK, new Source(Display.ItemDisplay.class, "DATA_ITEM_STACK_ID"));
        sources.put(MetaField.ITEM_DISPLAY_CONTEXT, new Source(Display.ItemDisplay.class, "DATA_ITEM_DISPLAY_ID"));

        sources.put(MetaField.TEXT_DISPLAY_TEXT, new Source(Display.TextDisplay.class, "DATA_TEXT_ID"));
        sources.put(MetaField.TEXT_DISPLAY_LINE_WIDTH, new Source(Display.TextDisplay.class, "DATA_LINE_WIDTH_ID"));
        sources.put(MetaField.TEXT_DISPLAY_BACKGROUND, new Source(Display.TextDisplay.class, "DATA_BACKGROUND_COLOR_ID"));
        sources.put(MetaField.TEXT_DISPLAY_OPACITY, new Source(Display.TextDisplay.class, "DATA_TEXT_OPACITY_ID"));
        sources.put(MetaField.TEXT_DISPLAY_STYLE, new Source(Display.TextDisplay.class, "DATA_STYLE_FLAGS_ID"));

        sources.put(MetaField.ITEM_ENTITY_STACK, new Source(ItemEntity.class, "DATA_ITEM"));

        List<String> missing = new ArrayList<>();
        for (MetaField field : MetaField.values()) {
            Source source = sources.get(field);
            if (source == null) {
                missing.add(field + " (no accessor mapped)");
                continue;
            }
            EntityDataAccessor<?> accessor = resolve(source);
            if (accessor == null) {
                missing.add(field + " (" + source.owner().getSimpleName() + "#" + source.name() + ")");
            }
            BY_FIELD[field.ordinal()] = accessor;
        }
        MISSING = Collections.unmodifiableList(missing);
    }

    private MetadataBindings2111() {
    }

    @Nullable
    private static EntityDataAccessor<?> resolve(Source source) {
        try {
            Field field = source.owner().getDeclaredField(source.name());
            field.setAccessible(true);
            return field.get(null) instanceof EntityDataAccessor<?> accessor ? accessor : null;
        } catch (ReflectiveOperationException | RuntimeException ex) {
            return null;
        }
    }

    /**
     * Returns the accessor for {@code field}; never {@code null} once {@link #missing()} is empty.
     */
    @SuppressWarnings("unchecked")
    static <T> EntityDataAccessor<T> accessor(MetaField field) {
        EntityDataAccessor<?> accessor = BY_FIELD[field.ordinal()];
        if (accessor == null) {
            throw new IllegalStateException("Metadata field " + field + " is not bound on this server");
        }
        return (EntityDataAccessor<T>) accessor;
    }

    public static List<String> missing() {
        return MISSING;
    }
}
