package me.stella.eidos.nms.v1_21_4.codec;

import me.stella.eidos.execution.primitive.AtomicSlot;
import me.stella.eidos.platform.bridge.ItemNbtBridge;
import net.minecraft.core.HolderLookup;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtIo;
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
 * 1.21.4 item NBT codec. Items are stored through {@code ItemStack.parseOptional} and
 * {@code ItemStack.saveOptional} on this version.
 */
public final class ItemNbt2104 implements ItemNbtBridge {

    private final AtomicSlot<HolderLookup.Provider> registryLookup = AtomicSlot.empty();

    @Override
    @Nullable
    public ItemStack deserializeItemFromNamedRootNbt(byte[] namedRootCompound) {
        if (namedRootCompound == null || namedRootCompound.length == 0) {
            return null;
        }
        try (DataInputStream in = new DataInputStream(new ByteArrayInputStream(namedRootCompound))) {
            CompoundTag tag = NbtIo.read(in);
            net.minecraft.world.item.ItemStack nms = net.minecraft.world.item.ItemStack.parseOptional(registries(), tag);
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
        if (nms.isEmpty() || !(nms.saveOptional(registries()) instanceof CompoundTag tag)) {
            return null;
        }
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
