package me.stella.eidos.nms.common.compose;

import me.stella.eidos.nms.common.contract.BundleCodec;
import me.stella.eidos.platform.bridge.PlatformBridge;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * Flattens nested bundles and re-chunks a packet sequence into bundles of at most
 * {@code maxPacketsPerBundle} packets, preserving order.
 */
public final class BundleComposer {

    private final BundleCodec codec;

    public BundleComposer(BundleCodec codec) {
        this.codec = Objects.requireNonNull(codec, "codec");
    }

    public List<Object> coalesceBounded(@Nullable List<Object> packets, int maxPacketsPerBundle) {
        if (packets == null || packets.size() <= 1) {
            return packets == null ? List.of() : packets;
        }
        int limit = Math.max(1, Math.min(PlatformBridge.MAX_BUNDLE_PACKETS, maxPacketsPerBundle));
        List<Object> flat = new ArrayList<>(packets.size() * 2);
        for (int i = 0; i < packets.size(); i++) {
            Object packet = packets.get(i);
            if (packet == null) {
                continue;
            }
            Iterable<?> inner = codec.unbundle(packet);
            if (inner == null) {
                flat.add(packet);
            } else {
                for (Object sub : inner) {
                    flat.add(sub);
                }
            }
        }
        return chunk(flat, limit);
    }

    /**
     * Chunks {@code packets} (none of them bundles) into bundles. Takes ownership of {@code packets}.
     */
    public List<Object> chunk(List<Object> packets, int maxPerBundle) {
        int size = packets.size();
        if (size == 0) {
            return List.of();
        }
        if (size == 1) {
            return List.of(packets.get(0));
        }
        if (size <= maxPerBundle) {
            return List.of(codec.bundle(packets));
        }
        List<Object> bundles = new ArrayList<>((size + maxPerBundle - 1) / maxPerBundle);
        for (int start = 0; start < size; start += maxPerBundle) {
            int end = Math.min(size, start + maxPerBundle);
            bundles.add(end - start == 1 ? packets.get(start) : codec.bundle(new ArrayList<>(packets.subList(start, end))));
        }
        return bundles;
    }

    public int packetCount(@Nullable List<Object> packets) {
        if (packets == null || packets.isEmpty()) {
            return 0;
        }
        int total = 0;
        for (int i = 0; i < packets.size(); i++) {
            Object packet = packets.get(i);
            if (packet == null) {
                continue;
            }
            Iterable<?> inner = codec.unbundle(packet);
            if (inner == null) {
                total++;
            } else {
                for (Object ignored : inner) {
                    total++;
                }
            }
        }
        return total;
    }
}
