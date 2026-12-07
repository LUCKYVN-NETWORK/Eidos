package me.stella.eidos.platform.bridge;

import org.bukkit.inventory.ItemStack;
import org.jetbrains.annotations.Nullable;

/**
 * Version-isolated NBT serialization and deserialization facet for {@link ItemStack}.
 */
public interface ItemNbtBridge {

    @Nullable
    default ItemStack deserializeItemFromNamedRootNbt(byte[] namedRootCompound) {
        return null;
    }

    byte @Nullable [] serializeItemToNamedRootNbt(ItemStack item);

    default void releaseRegistryCache() {
    }
}
