package me.stella.eidos.api;

import me.stella.eidos.effects.sfx.SfxConfig;
import me.stella.eidos.effects.sound.PacketSoundDispatcher;
import me.stella.eidos.execution.contract.ExecutionMode;
import me.stella.eidos.execution.engine.ResilientExecutionEngine;
import me.stella.eidos.platform.spatial.PlayerSpatialIndex;
import me.stella.eidos.platform.network.TrafficShaperConfig;
import org.bukkit.configuration.file.FileConfiguration;

import java.util.Locale;
import java.util.Objects;

/**
 * Immutable configuration for an {@link EidosRuntime} instance.
 * <p>
 * {@code defaultEntityExecutionMode} does not affect virtual entities: their position and metadata changes are
 * flushed by the shared async drain, at most once per 50 ms with one bundle per viewer, in every mode.
 * <p>
 * {@code renderRange} is the horizontal distance in blocks within which a viewer is sent a virtual entity:
 * {@link #RENDER_RANGE_VANILLA} (NaN) uses the vanilla tracking range of the entity's type (from
 * {@code spigot.yml}), limited by the viewer's send view distance; a number is used as given for every entity;
 * a value of {@code 0} or below means unlimited.
 * <p>
 * Out-of-range values are clamped, not rejected: {@code asyncThreads} to 2..32, {@code clientViewLimit} to at
 * least 0 (0 means no cap), {@code spatialSnapshotPeriodMillis} to at least 50, {@code maxSoundsPerTick} to at
 * least 1; a {@code null} {@code trafficShaper} becomes the defaults.
 *
 * @param asyncThreads                  size of the {@code ASYNC} thread pool
 * @param clientViewLimit               most non-pinned virtual entities one viewer sees at once, nearest first;
 *                                      0 for no cap (vanilla behaviour)
 * @param spatialSnapshotPeriodMillis   how often player positions are snapshotted, in milliseconds
 * @param maxSoundsPerTick              most aggregated sounds sent per 50 ms flush; lower-priority ones are
 *                                      dropped first
 * @param defaultEntityExecutionMode    kept for configuration compatibility; no effect, see above
 * @param defaultEffectExecutionMode    lane on which sound and particle dispatch is built and sent
 * @param trafficShaper                 per-viewer packet budgets
 * @param reloadGuardEnabled            whether Eidos blocks plugin-manager reloads while plugins depend on it
 * @param renderRange                   entity render range in blocks, see above
 * @param sfx                           synthesized SFX compilation and playback limits
 */
public record EidosConfig(
        int asyncThreads,
        int clientViewLimit,
        long spatialSnapshotPeriodMillis,
        int maxSoundsPerTick,
        @Deprecated ExecutionMode defaultEntityExecutionMode,
        ExecutionMode defaultEffectExecutionMode,
        TrafficShaperConfig trafficShaper,
        boolean reloadGuardEnabled,
        double renderRange,
        SfxConfig sfx
) {

    /** Marks the vanilla render range: per entity type, limited by the viewer's send view distance. */
    public static final double RENDER_RANGE_VANILLA = Double.NaN;

    /** The same as {@link #RENDER_RANGE_VANILLA}; the name earlier versions used for the default. */
    public static final double RENDER_RANGE_AUTO = RENDER_RANGE_VANILLA;

    public EidosConfig {
        asyncThreads = Math.max(2, Math.min(32, asyncThreads));
        clientViewLimit = Math.max(0, clientViewLimit);
        spatialSnapshotPeriodMillis = Math.max(50L, spatialSnapshotPeriodMillis);
        maxSoundsPerTick = Math.max(1, maxSoundsPerTick);
        Objects.requireNonNull(defaultEntityExecutionMode, "defaultEntityExecutionMode cannot be null");
        Objects.requireNonNull(defaultEffectExecutionMode, "defaultEffectExecutionMode cannot be null");
        trafficShaper = trafficShaper == null ? TrafficShaperConfig.defaults() : trafficShaper;
        renderRange = Double.isNaN(renderRange) ? renderRange : Math.max(0.0d, renderRange);
        sfx = sfx == null ? SfxConfig.defaults() : sfx;
    }

    /** Like the canonical constructor with default SFX configuration. */
    public EidosConfig(int asyncThreads,
                       int clientViewLimit,
                       long spatialSnapshotPeriodMillis,
                       int maxSoundsPerTick,
                       @Deprecated ExecutionMode defaultEntityExecutionMode,
                       ExecutionMode defaultEffectExecutionMode,
                       TrafficShaperConfig trafficShaper,
                       boolean reloadGuardEnabled,
                       double renderRange) {
        this(asyncThreads, clientViewLimit, spatialSnapshotPeriodMillis, maxSoundsPerTick,
                defaultEntityExecutionMode, defaultEffectExecutionMode, trafficShaper, reloadGuardEnabled,
                renderRange, SfxConfig.defaults());
    }

    /** Like the canonical constructor with the reload guard enabled, vanilla render range, and default SFX config. */
    public EidosConfig(int asyncThreads,
                       int clientViewLimit,
                       long spatialSnapshotPeriodMillis,
                       int maxSoundsPerTick,
                       @Deprecated ExecutionMode defaultEntityExecutionMode,
                       ExecutionMode defaultEffectExecutionMode,
                       TrafficShaperConfig trafficShaper) {
        this(asyncThreads, clientViewLimit, spatialSnapshotPeriodMillis, maxSoundsPerTick,
                defaultEntityExecutionMode, defaultEffectExecutionMode, trafficShaper, true, RENDER_RANGE_VANILLA,
                SfxConfig.defaults());
    }

    /** Like the canonical constructor with default traffic limits, reload guard enabled, vanilla render range, and default SFX config. */
    public EidosConfig(int asyncThreads,
                       int clientViewLimit,
                       long spatialSnapshotPeriodMillis,
                       int maxSoundsPerTick,
                       @Deprecated ExecutionMode defaultEntityExecutionMode,
                       ExecutionMode defaultEffectExecutionMode) {
        this(asyncThreads, clientViewLimit, spatialSnapshotPeriodMillis, maxSoundsPerTick,
                defaultEntityExecutionMode, defaultEffectExecutionMode, TrafficShaperConfig.defaults(), true,
                RENDER_RANGE_VANILLA, SfxConfig.defaults());
    }

    /**
     * The default configuration: virtual-thread lanes, vanilla render range, no view limit.
     *
     * @return a new configuration with default values
     */
    public static EidosConfig defaults() {
        return new EidosConfig(
                ResilientExecutionEngine.defaultAsyncThreadCount(),
                0,
                PlayerSpatialIndex.DEFAULT_REFRESH_MILLIS,
                PacketSoundDispatcher.DEFAULT_MAX_SOUNDS_PER_TICK,
                ExecutionMode.VIRTUAL,
                ExecutionMode.VIRTUAL,
                TrafficShaperConfig.defaults(),
                true,
                RENDER_RANGE_VANILLA,
                SfxConfig.defaults()
        );
    }

    /**
     * Reads the configuration from the plugin's {@code config.yml}; missing or unreadable keys use their
     * defaults and out-of-range values are clamped.
     *
     * @param yaml the loaded configuration, or {@code null} for the defaults
     * @return the configuration
     */
    public static EidosConfig fromYaml(FileConfiguration yaml) {
        if (yaml == null) {
            return defaults();
        }
        int configuredThreads = yaml.getInt("execution.async-threads", 0);
        int asyncThreads = configuredThreads > 0
                ? configuredThreads
                : ResilientExecutionEngine.defaultAsyncThreadCount();
        int viewLimit = yaml.getInt("virtual-entities.client-view-limit", 0);
        long snapshotMs = yaml.getLong("spatial-index.snapshot-period-millis", PlayerSpatialIndex.DEFAULT_REFRESH_MILLIS);
        int maxSounds = yaml.getInt("effects.sound.max-per-tick", PacketSoundDispatcher.DEFAULT_MAX_SOUNDS_PER_TICK);
        ExecutionMode entityMode = parseMode(yaml.getString("execution.entity-mode"), ExecutionMode.VIRTUAL);
        ExecutionMode effectMode = parseMode(yaml.getString("execution.effect-mode"), ExecutionMode.VIRTUAL);
        return new EidosConfig(asyncThreads, viewLimit, snapshotMs, maxSounds, entityMode, effectMode,
                TrafficShaperConfig.fromYaml(yaml), yaml.getBoolean("reload-guard.enabled", true),
                parseRenderRange(yaml.get("virtual-entities.render-range")), SfxConfig.fromYaml(yaml));
    }

    /**
     * {@code vanilla}, {@code auto} (the value earlier versions used for the server view distance, now the
     * same as {@code vanilla}), a missing or unreadable value: {@link #RENDER_RANGE_VANILLA}; a number: blocks.
     */
    static double parseRenderRange(Object raw) {
        if (raw instanceof Number number) {
            return number.doubleValue();
        }
        if (raw instanceof String text && !text.isBlank()) {
            try {
                return Double.parseDouble(text.trim());
            } catch (NumberFormatException ignored) {
                return RENDER_RANGE_VANILLA;
            }
        }
        return RENDER_RANGE_VANILLA;
    }

    /** Whether the render range is the vanilla per-type range rather than a number of blocks. */
    public boolean vanillaRenderRange() {
        return Double.isNaN(renderRange);
    }

    private static ExecutionMode parseMode(String raw, ExecutionMode fallback) {
        if (raw == null || raw.isBlank()) {
            return fallback;
        }
        try {
            return ExecutionMode.valueOf(raw.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException ignored) {
            return fallback;
        }
    }

    /**
     * Starts a builder holding the default values.
     *
     * @return a new builder
     */
    public static Builder builder() {
        return new Builder();
    }

    /** Mutable builder for {@link EidosConfig}; every setter is optional and returns this builder. */
    public static final class Builder {
        private int asyncThreads = ResilientExecutionEngine.defaultAsyncThreadCount();
        private int clientViewLimit = 0;
        private long spatialSnapshotPeriodMillis = PlayerSpatialIndex.DEFAULT_REFRESH_MILLIS;
        private int maxSoundsPerTick = PacketSoundDispatcher.DEFAULT_MAX_SOUNDS_PER_TICK;
        private ExecutionMode defaultEntityExecutionMode = ExecutionMode.VIRTUAL;
        private ExecutionMode defaultEffectExecutionMode = ExecutionMode.VIRTUAL;
        private TrafficShaperConfig trafficShaper = TrafficShaperConfig.defaults();
        private boolean reloadGuardEnabled = true;
        private double renderRange = RENDER_RANGE_VANILLA;
        private SfxConfig sfx = SfxConfig.defaults();

        /** Size of the {@code ASYNC} pool; clamped to 2..32 on build. */
        public Builder asyncThreads(int asyncThreads) {
            this.asyncThreads = asyncThreads;
            return this;
        }

        /** Most non-pinned entities one viewer sees at once; 0 for no cap. */
        public Builder clientViewLimit(int clientViewLimit) {
            this.clientViewLimit = clientViewLimit;
            return this;
        }

        /** Player position snapshot period in milliseconds; at least 50. */
        public Builder spatialSnapshotPeriodMillis(long millis) {
            this.spatialSnapshotPeriodMillis = millis;
            return this;
        }

        /** Most aggregated sounds per 50 ms flush; at least 1. */
        public Builder maxSoundsPerTick(int maxSoundsPerTick) {
            this.maxSoundsPerTick = maxSoundsPerTick;
            return this;
        }

        /**
         * Kept for compatibility; has no effect on virtual entities.
         *
         * @deprecated Virtual entities always flush via the shared async drain.
         */
        @Deprecated
        public Builder defaultEntityExecutionMode(ExecutionMode mode) {
            this.defaultEntityExecutionMode = Objects.requireNonNull(mode, "mode");
            return this;
        }

        /** Lane for sound and particle dispatch; not null. */
        public Builder defaultEffectExecutionMode(ExecutionMode mode) {
            this.defaultEffectExecutionMode = Objects.requireNonNull(mode, "mode");
            return this;
        }

        /** Per-viewer packet budgets; not null. */
        public Builder trafficShaper(TrafficShaperConfig trafficShaper) {
            this.trafficShaper = Objects.requireNonNull(trafficShaper, "trafficShaper");
            return this;
        }

        /** Whether Eidos blocks plugin-manager reloads while plugins depend on it. */
        public Builder reloadGuardEnabled(boolean reloadGuardEnabled) {
            this.reloadGuardEnabled = reloadGuardEnabled;
            return this;
        }

        /**
         * Horizontal render range in blocks, the same for every entity; {@code 0} or below is unlimited and
         * NaN is the vanilla range.
         */
        public Builder renderRange(double blocks) {
            this.renderRange = blocks;
            return this;
        }

        /**
         * The vanilla render range (the default): each entity type's tracking range, limited by the viewer's
         * send view distance.
         */
        public Builder renderRangeVanilla() {
            this.renderRange = RENDER_RANGE_VANILLA;
            return this;
        }

        /** The same as {@link #renderRangeVanilla()}. */
        public Builder renderRangeAuto() {
            return renderRangeVanilla();
        }

        /** Synthesized SFX compilation and playback limits; not null. */
        public Builder sfx(SfxConfig sfx) {
            this.sfx = Objects.requireNonNull(sfx, "sfx");
            return this;
        }

        /** Builds the immutable configuration, clamping out-of-range values. */
        public EidosConfig build() {
            return new EidosConfig(
                    asyncThreads, clientViewLimit, spatialSnapshotPeriodMillis, maxSoundsPerTick,
                    defaultEntityExecutionMode, defaultEffectExecutionMode, trafficShaper, reloadGuardEnabled,
                    renderRange, sfx
            );
        }
    }
}
