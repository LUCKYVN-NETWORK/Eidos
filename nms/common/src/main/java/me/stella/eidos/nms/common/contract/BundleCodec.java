package me.stella.eidos.nms.common.contract;

import org.jetbrains.annotations.Nullable;

import java.util.List;

/**
 * Version-specific bundle packet access and packet classification.
 */
public interface BundleCodec {

    /**
     * Wraps {@code packets} (two or more, none of them bundles) in one bundle packet.
     * The list is owned by the bundle afterwards and must not be modified by the caller.
     */
    Object bundle(List<Object> packets);

    /**
     * Returns the sub-packets of {@code packet} when it is a bundle, otherwise {@code null}.
     */
    @Nullable
    Iterable<?> unbundle(Object packet);

    PacketKind kind(Object packet);

    /**
     * Returns the number of fields in a {@link PacketKind#METADATA} packet, otherwise {@code 0}.
     */
    int metadataFieldCount(Object packet);
}
