package me.stella.eidos.platform.bridge;

import org.bukkit.Material;
import org.bukkit.World;
import org.jetbrains.annotations.Nullable;

import java.nio.file.Path;

/**
 * Packet and world-storage facet for block spoofing, head rotation, render/simulation distance,
 * and dimension directory resolution.
 */
public interface WorldPacketBridge {

    @Nullable
    default Object createFakeBlockPacket(int x, int y, int z, Material material, @Nullable String blockData) {
        return null;
    }

    @Nullable
    default Object createHeadRotationPacket(int entityId, float yaw) {
        return null;
    }

    @Nullable
    default Object createChunkRenderDistancePacket(int viewDistance) {
        return null;
    }

    @Nullable
    default Object createSimulationDistancePacket(int simulationDistance) {
        return null;
    }

    @Nullable
    default Path dimensionPath(World world) {
        return world == null ? null : world.getWorldFolder().toPath().toAbsolutePath();
    }
}
