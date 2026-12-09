package me.stella.eidos.nms.common.compose;

import me.stella.eidos.nms.common.contract.BundleCodec;
import me.stella.eidos.nms.common.contract.PacketKind;
import org.jetbrains.annotations.Nullable;

import java.util.Objects;

/**
 * Allocation-free wire-size estimates used by traffic shaping. The figures are deliberately coarse
 * upper-range guesses per {@link PacketKind}, not exact encoded sizes.
 */
public final class PacketBudget {

    private static final int BUNDLE_OVERHEAD = 8;
    private static final int METADATA_BASE = 16;
    private static final int METADATA_PER_FIELD = 14;

    private final BundleCodec codec;

    public PacketBudget(BundleCodec codec) {
        this.codec = Objects.requireNonNull(codec, "codec");
    }

    public int estimateBytes(@Nullable Object packet) {
        if (packet == null) {
            return 0;
        }
        PacketKind kind = codec.kind(packet);
        if (kind == PacketKind.BUNDLE) {
            int sum = BUNDLE_OVERHEAD;
            Iterable<?> inner = codec.unbundle(packet);
            if (inner != null) {
                for (Object sub : inner) {
                    sum += estimateBytes(sub);
                }
            }
            return sum;
        }
        if (kind == PacketKind.METADATA) {
            return METADATA_BASE + codec.metadataFieldCount(packet) * METADATA_PER_FIELD;
        }
        return fixedEstimate(kind);
    }

    static int fixedEstimate(PacketKind kind) {
        return switch (kind) {
            case ADD_ENTITY, PARTICLE -> 56;
            case POSITION_SYNC -> 48;
            case RELATIVE_MOVE, HEAD_ROTATION -> 16;
            case SOUND -> 40;
            case REMOVE_ENTITIES, BLOCK_UPDATE -> 24;
            case HUD_TEXT, BOSS_BAR -> 72;
            case WORLD_BORDER -> 64;
            default -> 48;
        };
    }
}
