package me.stella.eidos.nms.common.contract;

import net.kyori.adventure.text.Component;
import org.bukkit.Material;
import org.bukkit.inventory.ItemStack;
import org.jetbrains.annotations.Nullable;

/**
 * Builds one entity metadata packet. Obtained from {@link EntityPackets#metadata(int, int)}, used by a
 * single thread, and discarded after {@link #build()}.
 * <p>
 * Every {@code put} validates the field's {@link MetaType} and throws {@link IllegalArgumentException}
 * on a mismatch. Fields are encoded in call order.
 */
public interface MetadataWriter {

    MetadataWriter putByte(MetaField field, byte value);

    MetadataWriter putInt(MetaField field, int value);

    MetadataWriter putFloat(MetaField field, float value);

    MetadataWriter putBoolean(MetaField field, boolean value);

    MetadataWriter putVector3(MetaField field, float x, float y, float z);

    MetadataWriter putQuaternion(MetaField field, float x, float y, float z, float w);

    /**
     * @param degrees three angles (x, y, z); not retained after the call
     */
    MetadataWriter putRotations(MetaField field, float[] degrees);

    MetadataWriter putComponent(MetaField field, Component value);

    MetadataWriter putOptionalComponent(MetaField field, @Nullable Component value);

    /**
     * Copies {@code item} into the version's item representation at call time.
     */
    MetadataWriter putItem(MetaField field, @Nullable ItemStack item);

    /**
     * Skips the field when neither argument resolves to a block state.
     */
    MetadataWriter putBlockState(MetaField field, @Nullable Material material, @Nullable String blockData);

    /**
     * Writes an item display context id; ids the running version does not define are clamped by that
     * version's own lookup table.
     */
    MetadataWriter putDisplayContext(MetaField field, int contextId);

    boolean isEmpty();

    /**
     * Returns the metadata packet, including when no field was written.
     */
    Object build();
}
