package me.stella.eidos.nms.v1_21_4;

import me.stella.eidos.nms.common.access.EntityMetadataAccessors;
import me.stella.eidos.nms.common.bridge.AbstractPaper21Bridge;
import net.minecraft.core.Holder;
import net.minecraft.core.HolderLookup;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.protocol.game.ClientboundSoundPacket;
import net.minecraft.network.syncher.EntityDataAccessor;
import net.minecraft.network.syncher.SynchedEntityData;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.sounds.SoundEvent;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.entity.Display;
import net.minecraft.world.item.ItemStack;
import org.jetbrains.annotations.Nullable;
import org.joml.Quaternionf;
import org.joml.Vector3f;

/**
 * Minecraft 1.21.4 (and compatible 1.21.5-1.21.7) NMS bridge.
 */
public final class PaperBridge2104 extends AbstractPaper21Bridge {

    private static final EntityDataAccessor<Vector3f> DATA_TRANSLATION_ID =
            EntityMetadataAccessors.privateDataAccessor(Display.class, "DATA_TRANSLATION_ID");
    private static final EntityDataAccessor<Vector3f> DATA_SCALE_ID =
            EntityMetadataAccessors.privateDataAccessor(Display.class, "DATA_SCALE_ID");
    private static final EntityDataAccessor<Quaternionf> DATA_LEFT_ROTATION_ID =
            EntityMetadataAccessors.privateDataAccessor(Display.class, "DATA_LEFT_ROTATION_ID");
    private static final EntityDataAccessor<Quaternionf> DATA_RIGHT_ROTATION_ID =
            EntityMetadataAccessors.privateDataAccessor(Display.class, "DATA_RIGHT_ROTATION_ID");

    @Override
    public int protocolKey() {
        return 2104;
    }

    @Override
    public String targetVersion() {
        return "1.21.4";
    }

    @Override
    protected SynchedEntityData.DataValue<?> translationDataValue(float x, float y, float z) {
        return SynchedEntityData.DataValue.create(DATA_TRANSLATION_ID, new Vector3f(x, y, z));
    }

    @Override
    protected SynchedEntityData.DataValue<?> scaleDataValue(float x, float y, float z) {
        return SynchedEntityData.DataValue.create(DATA_SCALE_ID, new Vector3f(x, y, z));
    }

    @Override
    protected SynchedEntityData.DataValue<?> leftRotationDataValue(float x, float y, float z, float w) {
        return SynchedEntityData.DataValue.create(DATA_LEFT_ROTATION_ID, new Quaternionf(x, y, z, w));
    }

    @Override
    protected SynchedEntityData.DataValue<?> rightRotationDataValue(float x, float y, float z, float w) {
        return SynchedEntityData.DataValue.create(DATA_RIGHT_ROTATION_ID, new Quaternionf(x, y, z, w));
    }

    @Override
    @Nullable
    protected Object createKeyedSoundPacket(String soundKey, SoundSource source,
                                            double x, double y, double z,
                                            float volume, float pitch, long seed) {
        ResourceLocation location = ResourceLocation.tryParse(soundKey);
        if (location == null) {
            return null;
        }
        Holder<SoundEvent> holder = Holder.direct(SoundEvent.createVariableRangeEvent(location));
        return new ClientboundSoundPacket(holder, source, x, y, z, volume, pitch, seed);
    }

    @Override
    protected ItemStack parseNmsItemFromCompound(HolderLookup.Provider provider, CompoundTag tag) {
        return ItemStack.parseOptional(provider, tag);
    }

    @Override
    @Nullable
    protected CompoundTag saveNmsItemToCompound(HolderLookup.Provider provider, ItemStack nmsItem) {
        return nmsItem.saveOptional(provider) instanceof CompoundTag tag ? tag : null;
    }
}
