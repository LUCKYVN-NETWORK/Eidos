package me.stella.eidos.runtime.tracking;

import me.stella.eidos.platform.bridge.PlatformBridge;

import java.util.Objects;

/**
 * Single shared entity ID allocator delegating to {@link PlatformBridge#nextEntityId()}
 * so virtual entities never collide with each other or with server-managed entities.
 */
public final class VirtualEntityIdAllocator {

    private final PlatformBridge bridge;

    public VirtualEntityIdAllocator(PlatformBridge bridge) {
        this.bridge = Objects.requireNonNull(bridge, "bridge cannot be null");
    }

    public int nextId() {
        return bridge.nextEntityId();
    }
}
