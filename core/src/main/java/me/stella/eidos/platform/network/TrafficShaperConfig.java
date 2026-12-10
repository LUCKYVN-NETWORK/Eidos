package me.stella.eidos.platform.network;

import me.stella.eidos.platform.bridge.PlatformBridge;
import org.bukkit.configuration.file.FileConfiguration;

/**
 * Per-viewer packet traffic shaping and backpressure limits protecting client connection quality.
 *
 * <p>{@code decimateEntityUpdates} (default {@code false}) lets congested viewers skip some virtual entity
 * updates and receive a resync once the connection recovers. When {@code false}, every update is delivered, as
 * vanilla does.
 */
public record TrafficShaperConfig(
        int maxBundlePackets,
        int maxBytesPerViewerPerTick,
        int maxCosmeticPacketsPerViewerPerTick,
        int maxChunksPerViewerPerTick,
        long pacingDelayMillis,
        boolean decimateEntityUpdates
) {

    public static final int DEFAULT_MAX_BUNDLE_PACKETS = 128;
    public static final int DEFAULT_MAX_BYTES_PER_VIEWER_PER_TICK = 24_576;
    public static final int DEFAULT_MAX_COSMETIC_PACKETS_PER_VIEWER_PER_TICK = 48;
    public static final int DEFAULT_MAX_CHUNKS_PER_VIEWER_PER_TICK = 2;
    public static final long DEFAULT_PACING_DELAY_MILLIS = 25L;
    public static final boolean DEFAULT_DECIMATE_ENTITY_UPDATES = false;

    public TrafficShaperConfig {
        maxBundlePackets = Math.max(16, Math.min(PlatformBridge.MAX_BUNDLE_PACKETS, maxBundlePackets));
        maxBytesPerViewerPerTick = Math.max(1024, maxBytesPerViewerPerTick);
        maxCosmeticPacketsPerViewerPerTick = Math.max(1, maxCosmeticPacketsPerViewerPerTick);
        maxChunksPerViewerPerTick = Math.max(1, maxChunksPerViewerPerTick);
        pacingDelayMillis = Math.max(0L, pacingDelayMillis);
    }

    public static TrafficShaperConfig defaults() {
        return new TrafficShaperConfig(
                DEFAULT_MAX_BUNDLE_PACKETS,
                DEFAULT_MAX_BYTES_PER_VIEWER_PER_TICK,
                DEFAULT_MAX_COSMETIC_PACKETS_PER_VIEWER_PER_TICK,
                DEFAULT_MAX_CHUNKS_PER_VIEWER_PER_TICK,
                DEFAULT_PACING_DELAY_MILLIS,
                DEFAULT_DECIMATE_ENTITY_UPDATES
        );
    }

    public static TrafficShaperConfig fromYaml(FileConfiguration yaml) {
        if (yaml == null) {
            return defaults();
        }
        int maxCosmetic = yaml.contains("network.max-cosmetic-packets-per-viewer-per-tick")
                ? yaml.getInt("network.max-cosmetic-packets-per-viewer-per-tick", DEFAULT_MAX_COSMETIC_PACKETS_PER_VIEWER_PER_TICK)
                : yaml.getInt("network.max-cosmetic-packets-per-viewer-tick", DEFAULT_MAX_COSMETIC_PACKETS_PER_VIEWER_PER_TICK);
        return new TrafficShaperConfig(
                yaml.getInt("network.max-bundle-packets", DEFAULT_MAX_BUNDLE_PACKETS),
                yaml.getInt("network.max-bytes-per-viewer-per-tick", DEFAULT_MAX_BYTES_PER_VIEWER_PER_TICK),
                maxCosmetic,
                yaml.getInt("network.max-chunks-per-viewer-per-tick", DEFAULT_MAX_CHUNKS_PER_VIEWER_PER_TICK),
                yaml.getLong("network.pacing-delay-millis", DEFAULT_PACING_DELAY_MILLIS),
                yaml.getBoolean("network.decimate-entity-updates", DEFAULT_DECIMATE_ENTITY_UPDATES)
        );
    }

    public static Builder builder() {
        return new Builder();
    }

    public static final class Builder {
        private int maxBundlePackets = DEFAULT_MAX_BUNDLE_PACKETS;
        private int maxBytesPerViewerPerTick = DEFAULT_MAX_BYTES_PER_VIEWER_PER_TICK;
        private int maxCosmeticPacketsPerViewerPerTick = DEFAULT_MAX_COSMETIC_PACKETS_PER_VIEWER_PER_TICK;
        private int maxChunksPerViewerPerTick = DEFAULT_MAX_CHUNKS_PER_VIEWER_PER_TICK;
        private long pacingDelayMillis = DEFAULT_PACING_DELAY_MILLIS;
        private boolean decimateEntityUpdates = DEFAULT_DECIMATE_ENTITY_UPDATES;

        public Builder maxBundlePackets(int maxBundlePackets) {
            this.maxBundlePackets = maxBundlePackets;
            return this;
        }

        public Builder maxBytesPerViewerPerTick(int maxBytesPerViewerPerTick) {
            this.maxBytesPerViewerPerTick = maxBytesPerViewerPerTick;
            return this;
        }

        public Builder maxCosmeticPacketsPerViewerPerTick(int maxCosmeticPacketsPerViewerPerTick) {
            this.maxCosmeticPacketsPerViewerPerTick = maxCosmeticPacketsPerViewerPerTick;
            return this;
        }

        public Builder maxChunksPerViewerPerTick(int maxChunksPerViewerPerTick) {
            this.maxChunksPerViewerPerTick = maxChunksPerViewerPerTick;
            return this;
        }

        public Builder pacingDelayMillis(long pacingDelayMillis) {
            this.pacingDelayMillis = pacingDelayMillis;
            return this;
        }

        public Builder decimateEntityUpdates(boolean decimateEntityUpdates) {
            this.decimateEntityUpdates = decimateEntityUpdates;
            return this;
        }

        public TrafficShaperConfig build() {
            return new TrafficShaperConfig(
                    maxBundlePackets,
                    maxBytesPerViewerPerTick,
                    maxCosmeticPacketsPerViewerPerTick,
                    maxChunksPerViewerPerTick,
                    pacingDelayMillis,
                    decimateEntityUpdates
            );
        }
    }
}
