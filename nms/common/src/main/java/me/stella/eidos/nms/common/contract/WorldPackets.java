package me.stella.eidos.nms.common.contract;

import org.bukkit.Material;
import org.bukkit.World;
import org.jetbrains.annotations.Nullable;

import java.nio.file.Path;

/**
 * Block, view-distance, and world-storage access implemented per version.
 */
public interface WorldPackets {

    /**
     * Returns {@code null} when neither argument resolves to a block state.
     */
    @Nullable
    Object blockUpdate(int x, int y, int z, @Nullable Material material, @Nullable String blockData);

    /**
     * @param viewDistance already clamped to {@code [2, 32]}
     */
    Object chunkRadius(int viewDistance);

    /**
     * @param simulationDistance already clamped to {@code [2, 32]}
     */
    Object simulationDistance(int simulationDistance);

    @Nullable
    Path dimensionPath(World world);
}
