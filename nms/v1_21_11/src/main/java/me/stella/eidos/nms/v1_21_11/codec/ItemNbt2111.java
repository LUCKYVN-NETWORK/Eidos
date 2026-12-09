package me.stella.eidos.nms.v1_21_11.codec;

import me.stella.eidos.execution.primitive.AtomicSlot;
import me.stella.eidos.platform.bridge.ItemNbtBridge;
import net.minecraft.core.HolderLookup;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtIo;
import net.minecraft.util.ProblemReporter;
import net.minecraft.world.level.storage.TagValueInput;
import net.minecraft.world.level.storage.TagValueOutput;
import net.minecraft.world.level.storage.ValueInput;
import org.bukkit.Bukkit;
import org.bukkit.craftbukkit.CraftServer;
import org.bukkit.craftbukkit.inventory.CraftItemStack;
import org.bukkit.inventory.ItemStack;
import org.jetbrains.annotations.Nullable;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;

/**
 * 1.21.11 item NBT codec. Items are stored through {@code ValueInput}/{@code ValueOutput} with
 * {@code ItemStack.MAP_CODEC} on this version.
 */
public final class ItemNbt2111 implements ItemNbtBridge {

    private final AtomicSlot<HolderLookup.Provider> registryLookup = AtomicSlot.empty();

    @Override
    @Nullable
    public ItemStack deserializeItemFromNamedRootNbt(byte[] namedRootCompound) {
        if (namedRootCompound == null || namedRootCompound.length == 0) {
            return null;
        }
        try (DataInputStream in = new DataInputStream(new ByteArrayInputStream(namedRootCompound))) {
            CompoundTag tag = NbtIo.read(in);
            ValueInput input = TagValueInput.create(ProblemReporter.DISCARDING, registries(), tag);
            net.minecraft.world.item.ItemStack nms = input.read(net.minecraft.world.item.ItemStack.MAP_CODEC)
                    .orElse(net.minecraft.world.item.ItemStack.EMPTY);
            return nms.isEmpty() ? null : CraftItemStack.asBukkitCopy(nms);
        } catch (Exception ignored) {
            return null;
        }
    }

    @Override
    public byte @Nullable [] serializeItemToNamedRootNbt(@Nullable ItemStack item) {
        if (item == null || item.getType().isAir()) {
            return null;
        }
        net.minecraft.world.item.ItemStack nms = CraftItemStack.asNMSCopy(item);
        if (nms.isEmpty()) {
            return null;
        }
        TagValueOutput output = TagValueOutput.createWithContext(ProblemReporter.DISCARDING, registries());
        output.store(net.minecraft.world.item.ItemStack.MAP_CODEC, nms);
        CompoundTag tag = output.buildResult();
        try (ByteArrayOutputStream bytes = new ByteArrayOutputStream();
             DataOutputStream out = new DataOutputStream(bytes)) {
            NbtIo.write(tag, out);
            return bytes.toByteArray();
        } catch (Exception ignored) {
            return null;
        }
    }

    @Override
    public void releaseRegistryCache() {
        registryLookup.clear();
    }

    private HolderLookup.Provider registries() {
        return registryLookup.provide(() -> ((CraftServer) Bukkit.getServer()).getHandle().getServer().registryAccess());
    }
}
