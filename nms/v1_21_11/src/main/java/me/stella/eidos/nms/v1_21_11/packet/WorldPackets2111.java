package me.stella.eidos.nms.v1_21_11.packet;

import me.stella.eidos.nms.common.contract.WorldPackets;
import me.stella.eidos.nms.v1_21_11.codec.Types2111;
import net.minecraft.core.BlockPos;
import net.minecraft.network.protocol.game.ClientboundBlockUpdatePacket;
import net.minecraft.network.protocol.game.ClientboundSetChunkCacheRadiusPacket;
import net.minecraft.network.protocol.game.ClientboundSetSimulationDistancePacket;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.block.state.BlockState;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.craftbukkit.CraftWorld;
import org.jetbrains.annotations.Nullable;

import java.nio.file.Path;

/**
 * 1.21.11 block, view-distance, and dimension storage access.
 */
public final class WorldPackets2111 implements WorldPackets {

    @Override
    @Nullable
    public Object blockUpdate(int x, int y, int z, @Nullable Material material, @Nullable String blockData) {
        BlockState state = Types2111.blockState(material, blockData);
        return state == null ? null : new ClientboundBlockUpdatePacket(new BlockPos(x, y, z), state);
    }

    @Override
    public Object chunkRadius(int viewDistance) {
        return new ClientboundSetChunkCacheRadiusPacket(viewDistance);
    }

    @Override
    public Object simulationDistance(int simulationDistance) {
        return new ClientboundSetSimulationDistancePacket(simulationDistance);
    }

    @Override
    @Nullable
    public Path dimensionPath(World world) {
        ServerLevel level = ((CraftWorld) world).getHandle();
        return level.levelStorageAccess.getDimensionPath(level.dimension()).toAbsolutePath();
    }
}
