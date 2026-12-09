package me.stella.eidos.nms.v1_21_11.metadata;

import io.papermc.paper.adventure.PaperAdventure;
import me.stella.eidos.nms.common.contract.MetaField;
import me.stella.eidos.nms.common.contract.MetaType;
import me.stella.eidos.nms.common.contract.MetadataWriter;
import me.stella.eidos.nms.v1_21_11.codec.Types2111;
import net.kyori.adventure.text.Component;
import net.minecraft.network.protocol.game.ClientboundSetEntityDataPacket;
import net.minecraft.network.syncher.SynchedEntityData.DataValue;
import net.minecraft.world.item.ItemDisplayContext;
import net.minecraft.world.level.block.state.BlockState;
import org.bukkit.Material;
import org.bukkit.craftbukkit.inventory.CraftItemStack;
import org.bukkit.inventory.ItemStack;
import org.jetbrains.annotations.Nullable;
import org.joml.Quaternionf;
import org.joml.Quaternionfc;
import org.joml.Vector3f;
import org.joml.Vector3fc;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * 1.21.11 metadata packet builder. Display vectors and rotations are {@code Vector3fc} and
 * {@code Quaternionfc} accessors on this version.
 */
public final class MetadataWriter2111 implements MetadataWriter {

    private final int entityId;
    private final List<DataValue<?>> values;

    public MetadataWriter2111(int entityId, int expectedFields) {
        this.entityId = entityId;
        this.values = new ArrayList<>(Math.max(1, expectedFields));
    }

    private <T> MetadataWriter2111 add(MetaField field, MetaType type, T value) {
        field.require(type);
        values.add(DataValue.create(MetadataBindings2111.<T>accessor(field), value));
        return this;
    }

    @Override
    public MetadataWriter putByte(MetaField field, byte value) {
        return add(field, MetaType.BYTE, value);
    }

    @Override
    public MetadataWriter putInt(MetaField field, int value) {
        return add(field, MetaType.INT, value);
    }

    @Override
    public MetadataWriter putFloat(MetaField field, float value) {
        return add(field, MetaType.FLOAT, value);
    }

    @Override
    public MetadataWriter putBoolean(MetaField field, boolean value) {
        return add(field, MetaType.BOOLEAN, value);
    }

    @Override
    public MetadataWriter putVector3(MetaField field, float x, float y, float z) {
        return this.<Vector3fc>add(field, MetaType.VECTOR3, new Vector3f(x, y, z));
    }

    @Override
    public MetadataWriter putQuaternion(MetaField field, float x, float y, float z, float w) {
        return this.<Quaternionfc>add(field, MetaType.QUATERNION, new Quaternionf(x, y, z, w));
    }

    @Override
    public MetadataWriter putRotations(MetaField field, float[] degrees) {
        return add(field, MetaType.ROTATIONS, Types2111.rotations(degrees));
    }

    @Override
    public MetadataWriter putComponent(MetaField field, Component value) {
        return add(field, MetaType.COMPONENT, PaperAdventure.asVanilla(value));
    }

    @Override
    public MetadataWriter putOptionalComponent(MetaField field, @Nullable Component value) {
        return add(field, MetaType.OPTIONAL_COMPONENT,
                value == null ? Optional.empty() : Optional.of(PaperAdventure.asVanilla(value)));
    }

    @Override
    public MetadataWriter putItem(MetaField field, @Nullable ItemStack item) {
        return add(field, MetaType.ITEM,
                item == null ? net.minecraft.world.item.ItemStack.EMPTY : CraftItemStack.asNMSCopy(item));
    }

    @Override
    public MetadataWriter putBlockState(MetaField field, @Nullable Material material, @Nullable String blockData) {
        field.require(MetaType.BLOCK_STATE);
        BlockState state = Types2111.blockState(material, blockData);
        return state == null ? this : add(field, MetaType.BLOCK_STATE, state);
    }

    @Override
    public MetadataWriter putDisplayContext(MetaField field, int contextId) {
        return add(field, MetaType.DISPLAY_CONTEXT, ItemDisplayContext.BY_ID.apply(contextId).getId());
    }

    @Override
    public boolean isEmpty() {
        return values.isEmpty();
    }

    @Override
    public Object build() {
        return new ClientboundSetEntityDataPacket(entityId, values);
    }
}
