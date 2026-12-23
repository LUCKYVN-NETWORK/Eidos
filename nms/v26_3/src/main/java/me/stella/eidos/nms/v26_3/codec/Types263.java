package me.stella.eidos.nms.v26_3.codec;

import me.stella.eidos.runtime.entity.VirtualEntityType;
import net.minecraft.core.Rotations;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.SoundCategory;
import org.bukkit.craftbukkit.block.data.CraftBlockData;
import org.bukkit.craftbukkit.util.CraftMagicNumbers;
import org.bukkit.inventory.EquipmentSlot;
import org.jetbrains.annotations.Nullable;

import java.util.concurrent.ConcurrentHashMap;

/**
 * Bukkit and Eidos types to 1.21.11 NMS types, with bounded block-state caches.
 */
public final class Types263 {

    private static final int MAX_CACHE_ENTRIES = 1024;
    private static final ConcurrentHashMap<Material, BlockState> BLOCK_STATE_CACHE = new ConcurrentHashMap<>();
    private static final ConcurrentHashMap<String, BlockState> BLOCK_DATA_CACHE = new ConcurrentHashMap<>();

    private Types263() {
    }

    public static EntityType<?> entityType(VirtualEntityType type) {
        return switch (type) {
            case ARMOR_STAND -> EntityTypes.ARMOR_STAND;
            case BLOCK_DISPLAY -> EntityTypes.BLOCK_DISPLAY;
            case ITEM_DISPLAY -> EntityTypes.ITEM_DISPLAY;
            case TEXT_DISPLAY -> EntityTypes.TEXT_DISPLAY;
            case ITEM -> EntityTypes.ITEM;
        };
    }

    public static net.minecraft.world.entity.EquipmentSlot slot(EquipmentSlot slot) {
        return switch (slot) {
            case HAND -> net.minecraft.world.entity.EquipmentSlot.MAINHAND;
            case OFF_HAND -> net.minecraft.world.entity.EquipmentSlot.OFFHAND;
            case FEET -> net.minecraft.world.entity.EquipmentSlot.FEET;
            case LEGS -> net.minecraft.world.entity.EquipmentSlot.LEGS;
            case CHEST -> net.minecraft.world.entity.EquipmentSlot.CHEST;
            case HEAD -> net.minecraft.world.entity.EquipmentSlot.HEAD;
            case BODY -> net.minecraft.world.entity.EquipmentSlot.BODY;
            case SADDLE -> net.minecraft.world.entity.EquipmentSlot.SADDLE;
        };
    }

    public static SoundSource soundSource(@Nullable SoundCategory category) {
        if (category == null) {
            return SoundSource.MASTER;
        }
        return switch (category) {
            case MASTER -> SoundSource.MASTER;
            case MUSIC -> SoundSource.MUSIC;
            case RECORDS -> SoundSource.RECORDS;
            case WEATHER -> SoundSource.WEATHER;
            case BLOCKS -> SoundSource.BLOCKS;
            case HOSTILE -> SoundSource.HOSTILE;
            case NEUTRAL -> SoundSource.NEUTRAL;
            case PLAYERS -> SoundSource.PLAYERS;
            case AMBIENT -> SoundSource.AMBIENT;
            case VOICE -> SoundSource.VOICE;
            case UI -> SoundSource.UI;
            default -> SoundSource.MASTER;
        };
    }

    public static Rotations rotations(float[] degrees) {
        return Rotations.createWithoutValidityChecks(degrees[0], degrees[1], degrees[2]);
    }

    @Nullable
    public static BlockState blockState(@Nullable Material material, @Nullable String blockData) {
        if (blockData != null && !blockData.isBlank()) {
            BlockState cached = BLOCK_DATA_CACHE.get(blockData);
            if (cached != null) {
                return cached;
            }
            if (Bukkit.getServer() != null) {
                try {
                    BlockState parsed = ((CraftBlockData) Bukkit.createBlockData(blockData)).getState();
                    if (BLOCK_DATA_CACHE.size() >= MAX_CACHE_ENTRIES) {
                        BLOCK_DATA_CACHE.clear();
                    }
                    BLOCK_DATA_CACHE.putIfAbsent(blockData, parsed);
                    return parsed;
                } catch (IllegalArgumentException ignored) {
                    // Malformed block-data string: fall through to material or air instead of failing the packet build.
                }
            }
        }
        if (material == null) {
            return null;
        }
        BlockState cached = BLOCK_STATE_CACHE.get(material);
        if (cached != null) {
            return cached;
        }
        Block block = CraftMagicNumbers.getBlock(material);
        BlockState state = block != null ? block.defaultBlockState() : Blocks.AIR.defaultBlockState();
        if (BLOCK_STATE_CACHE.size() >= MAX_CACHE_ENTRIES) {
            BLOCK_STATE_CACHE.clear();
        }
        BLOCK_STATE_CACHE.putIfAbsent(material, state);
        return state;
    }
}
