package me.stella.eidos.nms.v1_21_8;

import me.stella.eidos.nms.common.AbstractPaper21Bridge;
import net.minecraft.core.Holder;
import net.minecraft.network.protocol.game.ClientboundSoundPacket;
import net.minecraft.network.syncher.EntityDataAccessor;
import net.minecraft.network.syncher.SynchedEntityData;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.sounds.SoundEvent;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.entity.Display;
import org.jetbrains.annotations.Nullable;
import org.joml.Quaternionf;
import org.joml.Vector3f;

/**
 * Minecraft 1.21.8 (and compatible 1.21.9-1.21.10) NMS bridge.
 */
public final class PaperBridge2108 extends AbstractPaper21Bridge {

    private static final EntityDataAccessor<Vector3f> DATA_TRANSLATION_ID =
            privateDataAccessor(Display.class, "DATA_TRANSLATION_ID");
    private static final EntityDataAccessor<Vector3f> DATA_SCALE_ID =
            privateDataAccessor(Display.class, "DATA_SCALE_ID");
    private static final EntityDataAccessor<Quaternionf> DATA_LEFT_ROTATION_ID =
            privateDataAccessor(Display.class, "DATA_LEFT_ROTATION_ID");
    private static final EntityDataAccessor<Quaternionf> DATA_RIGHT_ROTATION_ID =
            privateDataAccessor(Display.class, "DATA_RIGHT_ROTATION_ID");

    @Override
    public int protocolKey() {
        return 2108;
    }

    @Override
    public String targetVersion() {
        return "1.21.8";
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
}
