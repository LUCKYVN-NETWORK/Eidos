package me.stella.eidos.nms.v1_21_11.network;

import me.stella.eidos.nms.common.contract.ConnectionAccess;
import net.minecraft.network.protocol.Packet;
import net.minecraft.server.network.ServerCommonPacketListenerImpl;
import net.minecraft.server.network.ServerGamePacketListenerImpl;
import org.bukkit.craftbukkit.entity.CraftPlayer;
import org.bukkit.entity.Player;
import org.jetbrains.annotations.Nullable;

import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.lang.reflect.Field;

/**
 * 1.21.11 viewer connections. The public {@code connection} and {@code channel} fields are read through one
 * chained method handle, and the Netty calls through handles resolved once into constant fields, so this
 * module needs no Netty transport dependency. Backpressure probing degrades to "writable" / {@code -1L}
 * when the handles cannot be resolved.
 */
public final class Connections2111 implements ConnectionAccess {

    private static final @Nullable MethodHandle CHANNEL;
    private static final @Nullable MethodHandle IS_WRITABLE;
    private static final @Nullable MethodHandle UNSAFE;
    private static final @Nullable MethodHandle OUTBOUND_BUFFER;
    private static final @Nullable MethodHandle TOTAL_PENDING_WRITE_BYTES;

    static {
        MethodHandle channel = null;
        MethodHandle writable = null;
        MethodHandle unsafe = null;
        MethodHandle outbound = null;
        MethodHandle pending = null;
        try {
            MethodHandles.Lookup lookup = MethodHandles.publicLookup();
            Field connectionField = ServerCommonPacketListenerImpl.class.getField("connection");
            Field channelField = connectionField.getType().getField("channel");
            Class<?> channelType = channelField.getType();
            channel = MethodHandles.filterReturnValue(
                            lookup.unreflectGetter(connectionField), lookup.unreflectGetter(channelField))
                    .asType(MethodType.methodType(Object.class, Object.class));
            writable = lookup.findVirtual(channelType, "isWritable", MethodType.methodType(boolean.class))
                    .asType(MethodType.methodType(boolean.class, Object.class));
            Class<?> unsafeType = channelType.getMethod("unsafe").getReturnType();
            Class<?> outboundType = unsafeType.getMethod("outboundBuffer").getReturnType();
            unsafe = lookup.findVirtual(channelType, "unsafe", MethodType.methodType(unsafeType))
                    .asType(MethodType.methodType(Object.class, Object.class));
            outbound = lookup.findVirtual(unsafeType, "outboundBuffer", MethodType.methodType(outboundType))
                    .asType(MethodType.methodType(Object.class, Object.class));
            pending = lookup.findVirtual(outboundType, "totalPendingWriteBytes", MethodType.methodType(long.class))
                    .asType(MethodType.methodType(long.class, Object.class));
        } catch (ReflectiveOperationException | RuntimeException ignored) {
            // Handles left null; probing reports "writable" and -1L.
        }
        CHANNEL = channel;
        IS_WRITABLE = writable;
        UNSAFE = unsafe;
        OUTBOUND_BUFFER = outbound;
        TOTAL_PENDING_WRITE_BYTES = pending;
    }

    @Override
    @Nullable
    public Object resolve(Player viewer) {
        return ((CraftPlayer) viewer).getHandle().connection;
    }

    @Override
    public boolean isConnected(@Nullable Object handle) {
        return handle instanceof ServerGamePacketListenerImpl conn && !conn.isDisconnected();
    }

    @Override
    public boolean isWritable(@Nullable Object handle) {
        if (!(handle instanceof ServerGamePacketListenerImpl conn) || conn.isDisconnected()) {
            return false;
        }
        if (CHANNEL == null || IS_WRITABLE == null) {
            return true;
        }
        try {
            Object channel = (Object) CHANNEL.invokeExact((Object) conn);
            return channel != null && (boolean) IS_WRITABLE.invokeExact(channel);
        } catch (Throwable ignored) {
            return true;
        }
    }

    @Override
    public long pendingOutboundBytes(@Nullable Object handle) {
        if (!(handle instanceof ServerGamePacketListenerImpl conn) || conn.isDisconnected()
                || CHANNEL == null || UNSAFE == null || OUTBOUND_BUFFER == null || TOTAL_PENDING_WRITE_BYTES == null) {
            return -1L;
        }
        try {
            Object channel = (Object) CHANNEL.invokeExact((Object) conn);
            if (channel == null) {
                return -1L;
            }
            Object unsafe = (Object) UNSAFE.invokeExact(channel);
            Object outbound = unsafe == null ? null : (Object) OUTBOUND_BUFFER.invokeExact(unsafe);
            return outbound == null ? -1L : (long) TOTAL_PENDING_WRITE_BYTES.invokeExact(outbound);
        } catch (Throwable ignored) {
            return -1L;
        }
    }

    @Override
    public void send(Object handle, Object packet) {
        if (handle instanceof ServerGamePacketListenerImpl conn && !conn.isDisconnected()) {
            conn.send((Packet<?>) packet);
        }
    }
}
