package me.stella.eidos.api;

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
 */
public record EidosConfig(
        int asyncThreads,
        int clientViewLimit,
        long spatialSnapshotPeriodMillis,
        int maxSoundsPerTick,
        ExecutionMode defaultEntityExecutionMode,
        ExecutionMode defaultEffectExecutionMode,
        TrafficShaperConfig trafficShaper,
        boolean reloadGuardEnabled,
        double renderRange
) {

    /** Marks the vanilla render range: per entity type, limited by the viewer's send view distance. */
    public static final double RENDER_RANGE_VANILLA = Double.NaN;

    /** The same as {@link #RENDER_RANGE_VANILLA}; the name earlier versions used for the default. */
    public static final double RENDER_RANGE_AUTO = RENDER_RANGE_VANILLA;

    public EidosConfig {
        asyncThreads = Math.max(2, Math.min(32, asyncThreads));
        clientViewLimit = Math.max(1, clientViewLimit);
        spatialSnapshotPeriodMillis = Math.max(50L, spatialSnapshotPeriodMillis);
        maxSoundsPerTick = Math.max(1, maxSoundsPerTick);
        Objects.requireNonNull(defaultEntityExecutionMode, "defaultEntityExecutionMode cannot be null");
        Objects.requireNonNull(defaultEffectExecutionMode, "defaultEffectExecutionMode cannot be null");
        trafficShaper = trafficShaper == null ? TrafficShaperConfig.defaults() : trafficShaper;
        renderRange = Double.isNaN(renderRange) ? renderRange : Math.max(0.0d, renderRange);
    }

    public EidosConfig(int asyncThreads,
                       int clientViewLimit,
                       long spatialSnapshotPeriodMillis,
                       int maxSoundsPerTick,
                       ExecutionMode defaultEntityExecutionMode,
                       ExecutionMode defaultEffectExecutionMode,
                       TrafficShaperConfig trafficShaper) {
        this(asyncThreads, clientViewLimit, spatialSnapshotPeriodMillis, maxSoundsPerTick,
                defaultEntityExecutionMode, defaultEffectExecutionMode, trafficShaper, true, RENDER_RANGE_VANILLA);
    }

    public EidosConfig(int asyncThreads,
                       int clientViewLimit,
                       long spatialSnapshotPeriodMillis,
                       int maxSoundsPerTick,
                       ExecutionMode defaultEntityExecutionMode,
                       ExecutionMode defaultEffectExecutionMode) {
        this(asyncThreads, clientViewLimit, spatialSnapshotPeriodMillis, maxSoundsPerTick,
                defaultEntityExecutionMode, defaultEffectExecutionMode, TrafficShaperConfig.defaults(), true, RENDER_RANGE_VANILLA);
    }

    public static EidosConfig defaults() {
        return new EidosConfig(
                ResilientExecutionEngine.defaultAsyncThreadCount(),
                50,
                PlayerSpatialIndex.DEFAULT_REFRESH_MILLIS,
                PacketSoundDispatcher.DEFAULT_MAX_SOUNDS_PER_TICK,
                ExecutionMode.VIRTUAL,
                ExecutionMode.VIRTUAL,
                TrafficShaperConfig.defaults(),
                true,
                RENDER_RANGE_VANILLA
        );
    }

    public static EidosConfig fromYaml(FileConfiguration yaml) {
        if (yaml == null) {
            return defaults();
        }
        int configuredThreads = yaml.getInt("execution.async-threads", 0);
        int asyncThreads = configuredThreads > 0
                ? configuredThreads
                : ResilientExecutionEngine.defaultAsyncThreadCount();
        int viewLimit = yaml.getInt("virtual-entities.client-view-limit", 50);
        long snapshotMs = yaml.getLong("spatial-index.snapshot-period-millis", PlayerSpatialIndex.DEFAULT_REFRESH_MILLIS);
        int maxSounds = yaml.getInt("effects.sound.max-per-tick", PacketSoundDispatcher.DEFAULT_MAX_SOUNDS_PER_TICK);
        ExecutionMode entityMode = parseMode(yaml.getString("execution.entity-mode"), ExecutionMode.VIRTUAL);
        ExecutionMode effectMode = parseMode(yaml.getString("execution.effect-mode"), ExecutionMode.VIRTUAL);
        return new EidosConfig(asyncThreads, viewLimit, snapshotMs, maxSounds, entityMode, effectMode,
                TrafficShaperConfig.fromYaml(yaml), yaml.getBoolean("reload-guard.enabled", true),
                parseRenderRange(yaml.get("virtual-entities.render-range")));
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

    public static Builder builder() {
        return new Builder();
    }

    public static final class Builder {
        private int asyncThreads = ResilientExecutionEngine.defaultAsyncThreadCount();
        private int clientViewLimit = 50;
        private long spatialSnapshotPeriodMillis = PlayerSpatialIndex.DEFAULT_REFRESH_MILLIS;
        private int maxSoundsPerTick = PacketSoundDispatcher.DEFAULT_MAX_SOUNDS_PER_TICK;
        private ExecutionMode defaultEntityExecutionMode = ExecutionMode.VIRTUAL;
        private ExecutionMode defaultEffectExecutionMode = ExecutionMode.VIRTUAL;
        private TrafficShaperConfig trafficShaper = TrafficShaperConfig.defaults();
        private boolean reloadGuardEnabled = true;
        private double renderRange = RENDER_RANGE_VANILLA;

        public Builder asyncThreads(int asyncThreads) {
            this.asyncThreads = asyncThreads;
            return this;
        }

        public Builder clientViewLimit(int clientViewLimit) {
            this.clientViewLimit = clientViewLimit;
            return this;
        }

        public Builder spatialSnapshotPeriodMillis(long millis) {
            this.spatialSnapshotPeriodMillis = millis;
            return this;
        }

        public Builder maxSoundsPerTick(int maxSoundsPerTick) {
            this.maxSoundsPerTick = maxSoundsPerTick;
            return this;
        }

        public Builder defaultEntityExecutionMode(ExecutionMode mode) {
            this.defaultEntityExecutionMode = Objects.requireNonNull(mode, "mode");
            return this;
        }

        public Builder defaultEffectExecutionMode(ExecutionMode mode) {
            this.defaultEffectExecutionMode = Objects.requireNonNull(mode, "mode");
            return this;
        }

        public Builder trafficShaper(TrafficShaperConfig trafficShaper) {
            this.trafficShaper = Objects.requireNonNull(trafficShaper, "trafficShaper");
            return this;
        }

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

        public EidosConfig build() {
            return new EidosConfig(
                    asyncThreads, clientViewLimit, spatialSnapshotPeriodMillis, maxSoundsPerTick,
                    defaultEntityExecutionMode, defaultEffectExecutionMode, trafficShaper, reloadGuardEnabled,
                    renderRange
            );
        }
    }
}
