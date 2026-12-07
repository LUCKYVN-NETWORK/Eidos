package me.stella.eidos.nms.common.access;

import net.minecraft.core.Rotations;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.game.ClientboundUpdateAttributesPacket;
import net.minecraft.network.syncher.EntityDataAccessor;
import net.minecraft.network.syncher.SynchedEntityData;
import net.minecraft.server.network.ServerCommonPacketListenerImpl;
import net.minecraft.world.entity.Display;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.decoration.ArmorStand;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.item.ItemDisplayContext;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.state.BlockState;
import org.jetbrains.annotations.Nullable;

import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Reflectively resolved NMS metadata accessors, constructors, and Netty channel handles.
 */
public final class EntityMetadataAccessors {

    public static final @Nullable AtomicInteger NMS_ENTITY_COUNTER = resolveNmsEntityCounter();
    public static final AtomicInteger FALLBACK_ENTITY_COUNTER = new AtomicInteger(Integer.MAX_VALUE - 16_000_000);

    // Entity base accessors
    public static final EntityDataAccessor<Byte> ENTITY_FLAGS =
            privateDataAccessor(Entity.class, "DATA_SHARED_FLAGS_ID");
    public static final EntityDataAccessor<Optional<Component>> ENTITY_CUSTOM_NAME =
            privateDataAccessor(Entity.class, "DATA_CUSTOM_NAME");
    public static final EntityDataAccessor<Boolean> ENTITY_CUSTOM_NAME_VISIBLE =
            privateDataAccessor(Entity.class, "DATA_CUSTOM_NAME_VISIBLE");
    public static final EntityDataAccessor<Boolean> ENTITY_NO_GRAVITY =
            privateDataAccessor(Entity.class, "DATA_NO_GRAVITY");

    // ArmorStand accessors
    public static final EntityDataAccessor<Byte> ARMOR_STAND_FLAGS =
            privateDataAccessor(ArmorStand.class, "DATA_CLIENT_FLAGS");
    public static final EntityDataAccessor<Rotations> ARMOR_STAND_HEAD =
            privateDataAccessor(ArmorStand.class, "DATA_HEAD_POSE");
    public static final EntityDataAccessor<Rotations> ARMOR_STAND_BODY =
            privateDataAccessor(ArmorStand.class, "DATA_BODY_POSE");
    public static final EntityDataAccessor<Rotations> ARMOR_STAND_LEFT_ARM =
            privateDataAccessor(ArmorStand.class, "DATA_LEFT_ARM_POSE");
    public static final EntityDataAccessor<Rotations> ARMOR_STAND_RIGHT_ARM =
            privateDataAccessor(ArmorStand.class, "DATA_RIGHT_ARM_POSE");
    public static final EntityDataAccessor<Rotations> ARMOR_STAND_LEFT_LEG =
            privateDataAccessor(ArmorStand.class, "DATA_LEFT_LEG_POSE");
    public static final EntityDataAccessor<Rotations> ARMOR_STAND_RIGHT_LEG =
            privateDataAccessor(ArmorStand.class, "DATA_RIGHT_LEG_POSE");

    // Display accessors (non-JOML)
    public static final EntityDataAccessor<Integer> DISPLAY_INTERP_START =
            privateDataAccessor(Display.class, "DATA_TRANSFORMATION_INTERPOLATION_START_DELTA_TICKS_ID");
    public static final EntityDataAccessor<Integer> DISPLAY_INTERP_DURATION =
            privateDataAccessor(Display.class, "DATA_TRANSFORMATION_INTERPOLATION_DURATION_ID");
    public static final EntityDataAccessor<Integer> DISPLAY_POS_ROT_DURATION =
            privateDataAccessor(Display.class, "DATA_POS_ROT_INTERPOLATION_DURATION_ID");
    public static final EntityDataAccessor<Byte> DISPLAY_BILLBOARD =
            privateDataAccessor(Display.class, "DATA_BILLBOARD_RENDER_CONSTRAINTS_ID");
    public static final EntityDataAccessor<Integer> DISPLAY_BRIGHTNESS =
            privateDataAccessor(Display.class, "DATA_BRIGHTNESS_OVERRIDE_ID");
    public static final EntityDataAccessor<Float> DISPLAY_VIEW_RANGE =
            privateDataAccessor(Display.class, "DATA_VIEW_RANGE_ID");
    public static final EntityDataAccessor<Float> DISPLAY_SHADOW_RADIUS =
            privateDataAccessor(Display.class, "DATA_SHADOW_RADIUS_ID");
    public static final EntityDataAccessor<Float> DISPLAY_SHADOW_STRENGTH =
            privateDataAccessor(Display.class, "DATA_SHADOW_STRENGTH_ID");
    public static final EntityDataAccessor<Float> DISPLAY_WIDTH =
            privateDataAccessor(Display.class, "DATA_WIDTH_ID");
    public static final EntityDataAccessor<Float> DISPLAY_HEIGHT =
            privateDataAccessor(Display.class, "DATA_HEIGHT_ID");
    public static final EntityDataAccessor<Integer> DISPLAY_GLOW_COLOR =
            privateDataAccessor(Display.class, "DATA_GLOW_COLOR_OVERRIDE_ID");

    public static final EntityDataAccessor<BlockState> BLOCK_DISPLAY_STATE =
            privateDataAccessor(Display.BlockDisplay.class, "DATA_BLOCK_STATE_ID");
    public static final EntityDataAccessor<ItemStack> ITEM_DISPLAY_STACK =
            privateDataAccessor(Display.ItemDisplay.class, "DATA_ITEM_STACK_ID");
    public static final EntityDataAccessor<Byte> ITEM_DISPLAY_CONTEXT =
            privateDataAccessor(Display.ItemDisplay.class, "DATA_ITEM_DISPLAY_ID");

    public static final EntityDataAccessor<Component> TEXT_DISPLAY_TEXT =
            privateDataAccessor(Display.TextDisplay.class, "DATA_TEXT_ID");
    public static final EntityDataAccessor<Integer> TEXT_DISPLAY_LINE_WIDTH =
            privateDataAccessor(Display.TextDisplay.class, "DATA_LINE_WIDTH_ID");
    public static final EntityDataAccessor<Integer> TEXT_DISPLAY_BACKGROUND =
            privateDataAccessor(Display.TextDisplay.class, "DATA_BACKGROUND_COLOR_ID");
    public static final EntityDataAccessor<Byte> TEXT_DISPLAY_OPACITY =
            privateDataAccessor(Display.TextDisplay.class, "DATA_TEXT_OPACITY_ID");
    public static final EntityDataAccessor<Byte> TEXT_DISPLAY_STYLE =
            privateDataAccessor(Display.TextDisplay.class, "DATA_STYLE_FLAGS_ID");

    // ItemEntity accessor
    public static final EntityDataAccessor<ItemStack> ITEM_ENTITY_STACK =
            privateDataAccessor(ItemEntity.class, "DATA_ITEM");

    // Pre-allocated DataValue singletons
    public static final SynchedEntityData.DataValue<Integer> INTERP_DELAY_ZERO =
            SynchedEntityData.DataValue.create(DISPLAY_INTERP_START, 0);
    public static final SynchedEntityData.DataValue<Integer> INTERP_DURATION_ZERO =
            SynchedEntityData.DataValue.create(DISPLAY_INTERP_DURATION, 0);
    public static final SynchedEntityData.DataValue<Byte> ITEM_FIXED_DISPLAY =
            SynchedEntityData.DataValue.create(ITEM_DISPLAY_CONTEXT, ItemDisplayContext.FIXED.getId());

    public static final Constructor<ClientboundUpdateAttributesPacket> ATTRIBUTE_PACKET_CONSTRUCTOR;
    public static final @Nullable Field CONNECTION_FIELD = resolveField(ServerCommonPacketListenerImpl.class, "connection");
    public static final @Nullable Field CHANNEL_FIELD = resolveChannelField();
    public static final @Nullable Method CHANNEL_IS_WRITABLE = resolveChannelWritableMethod();
    public static final @Nullable Method CHANNEL_UNSAFE = resolveChannelUnsafeMethod();
    public static final @Nullable Method OUTBOUND_BUFFER = resolveOutboundBufferMethod(CHANNEL_UNSAFE);
    public static final @Nullable Method TOTAL_PENDING_WRITE_BYTES = resolvePendingBytesMethod(OUTBOUND_BUFFER);

    static {
        try {
            ATTRIBUTE_PACKET_CONSTRUCTOR = ClientboundUpdateAttributesPacket.class.getDeclaredConstructor(int.class, List.class);
            ATTRIBUTE_PACKET_CONSTRUCTOR.setAccessible(true);
        } catch (NoSuchMethodException ex) {
            throw new ExceptionInInitializerError(ex);
        }
    }

    private EntityMetadataAccessors() {
    }

    public static void verifyInitialized() {
        if (ENTITY_FLAGS == null) {
            throw new IllegalStateException("EntityDataAccessors failed to initialize");
        }
    }

    @SuppressWarnings("unchecked")
    public static <T> EntityDataAccessor<T> privateDataAccessor(Class<?> owner, String fieldName) {
        try {
            Field field = owner.getDeclaredField(fieldName);
            field.setAccessible(true);
            return (EntityDataAccessor<T>) field.get(null);
        } catch (ReflectiveOperationException ex) {
            ExceptionInInitializerError error = new ExceptionInInitializerError(
                    "Failed to resolve EntityDataAccessor " + owner.getName() + "#" + fieldName
            );
            error.initCause(ex);
            throw error;
        }
    }

    @Nullable
    private static AtomicInteger resolveNmsEntityCounter() {
        try {
            Field field = Entity.class.getDeclaredField("ENTITY_COUNTER");
            field.setAccessible(true);
            return (AtomicInteger) field.get(null);
        } catch (Throwable ignored) {
            return null;
        }
    }

    @Nullable
    private static Field resolveField(Class<?> owner, String name) {
        Class<?> current = owner;
        while (current != null) {
            try {
                Field field = current.getDeclaredField(name);
                field.setAccessible(true);
                return field;
            } catch (NoSuchFieldException ignored) {
                current = current.getSuperclass();
            }
        }
        return null;
    }

    @Nullable
    private static Field resolveChannelField() {
        try {
            Class<?> connClass = Class.forName("net.minecraft.network.Connection");
            Field field = connClass.getDeclaredField("channel");
            field.setAccessible(true);
            return field;
        } catch (Throwable ignored) {
            return null;
        }
    }

    @Nullable
    private static Method resolveChannelWritableMethod() {
        try {
            Class<?> channelClass = Class.forName("io.netty.channel.Channel");
            return channelClass.getMethod("isWritable");
        } catch (Throwable ignored) {
            return null;
        }
    }

    @Nullable
    private static Method resolveChannelUnsafeMethod() {
        try {
            Class<?> channelClass = Class.forName("io.netty.channel.Channel");
            return channelClass.getMethod("unsafe");
        } catch (Throwable ignored) {
            return null;
        }
    }

    @Nullable
    private static Method resolveOutboundBufferMethod(@Nullable Method channelUnsafeMethod) {
        if (channelUnsafeMethod == null) {
            return null;
        }
        try {
            return channelUnsafeMethod.getReturnType().getMethod("outboundBuffer");
        } catch (Throwable ignored) {
            return null;
        }
    }

    @Nullable
    private static Method resolvePendingBytesMethod(@Nullable Method outboundBufferMethod) {
        if (outboundBufferMethod == null) {
            return null;
        }
        try {
            return outboundBufferMethod.getReturnType().getMethod("totalPendingWriteBytes");
        } catch (Throwable ignored) {
            return null;
        }
    }
}
