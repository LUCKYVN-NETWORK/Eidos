package me.stella.eidos.nms.common.contract;

import org.bukkit.entity.Player;
import org.jetbrains.annotations.Nullable;

/**
 * Viewer connection handles and sends, implemented per version. Handles are opaque and must not be
 * retained past the viewer's session.
 */
public interface ConnectionAccess {

    @Nullable
    Object resolve(Player viewer);

    boolean isConnected(@Nullable Object handle);

    /**
     * Returns {@code false} while the channel reports write-buffer backpressure.
     */
    boolean isWritable(@Nullable Object handle);

    /**
     * Returns pending outbound bytes, or {@code -1L} when the version cannot report it.
     */
    long pendingOutboundBytes(@Nullable Object handle);

    void send(Object handle, Object packet);
}
