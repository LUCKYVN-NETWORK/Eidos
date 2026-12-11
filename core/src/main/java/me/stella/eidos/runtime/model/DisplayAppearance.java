package me.stella.eidos.runtime.model;

import java.util.Objects;

/**
 * Immutable display entity visual settings, with the vanilla display defaults in {@link #DEFAULT}.
 *
 * @param billboard      how the display turns towards the viewer
 * @param blockLight     block light override 0..15, or -1 to use the light of the world
 * @param skyLight       sky light override 0..15, or -1 to use the light of the world; both must be negative
 *                       for the world light to apply
 * @param glowing        whether the display has the glowing outline
 * @param glowColorRgb   outline colour as {@code 0xRRGGBB}, or -1 for the default colour
 * @param shadowRadius   shadow radius in blocks, 0 for no shadow
 * @param shadowStrength shadow opacity factor, 1.0 is the default
 * @param viewRange      render distance multiplier, 1.0 is the default
 * @param width          culling box width in blocks; 0 leaves the client default
 * @param height         culling box height in blocks; 0 leaves the client default
 */
public record DisplayAppearance(
        Billboard billboard,
        int blockLight,
        int skyLight,
        boolean glowing,
        int glowColorRgb,
        float shadowRadius,
        float shadowStrength,
        float viewRange,
        float width,
        float height
) {

    /** How a display turns towards the viewer; the ids are the client's. */
    public enum Billboard {
        /** Does not turn (default). */
        FIXED((byte) 0),
        /** Turns around the vertical axis only. */
        VERTICAL((byte) 1),
        /** Turns around the horizontal axis only. */
        HORIZONTAL((byte) 2),
        /** Turns around both axes, always facing the viewer. */
        CENTER((byte) 3);

        private final byte id;

        Billboard(byte id) {
            this.id = id;
        }

        /**
         * The id sent to the client.
         *
         * @return 0 for {@link #FIXED} to 3 for {@link #CENTER}
         */
        public byte id() {
            return id;
        }
    }

    /** World light, no glow, no shadow, fixed billboard, default view range and culling. */
    public static final DisplayAppearance DEFAULT = new DisplayAppearance(
            Billboard.FIXED, -1, -1, false, -1, 0.0f, 1.0f, 1.0f, 0.0f, 0.0f
    );

    public DisplayAppearance {
        Objects.requireNonNull(billboard, "billboard cannot be null");
    }

    /**
     * The brightness override as the client's packed int (block light shifted left 4 plus sky light shifted
     * left 20, each clamped to 0..15).
     *
     * @return the packed value, or -1 when both lights are negative (no override)
     */
    public int packedBrightness() {
        if (blockLight < 0 && skyLight < 0) {
            return -1;
        }
        int b = Math.max(0, Math.min(15, blockLight));
        int s = Math.max(0, Math.min(15, skyLight));
        return (b << 4) | (s << 20);
    }

    /**
     * Starts a builder initialised with this appearance.
     *
     * @return a new builder
     */
    public Builder toBuilder() {
        return new Builder(this);
    }

    /**
     * Starts a builder holding {@link #DEFAULT}.
     *
     * @return a new builder
     */
    public static Builder builder() {
        return new Builder();
    }

    /** Builder for {@link DisplayAppearance}; unset parts keep their default values. */
    public static final class Builder {
        private Billboard billboard = Billboard.FIXED;
        private int blockLight = -1;
        private int skyLight = -1;
        private boolean glowing;
        private int glowColorRgb = -1;
        private float shadowRadius;
        private float shadowStrength = 1.0f;
        private float viewRange = 1.0f;
        private float width;
        private float height;

        private Builder() {
        }

        private Builder(DisplayAppearance current) {
            this.billboard = current.billboard;
            this.blockLight = current.blockLight;
            this.skyLight = current.skyLight;
            this.glowing = current.glowing;
            this.glowColorRgb = current.glowColorRgb;
            this.shadowRadius = current.shadowRadius;
            this.shadowStrength = current.shadowStrength;
            this.viewRange = current.viewRange;
            this.width = current.width;
            this.height = current.height;
        }

        /** Sets how the display turns towards the viewer; not null. */
        public Builder billboard(Billboard billboard) {
            this.billboard = Objects.requireNonNull(billboard, "billboard");
            return this;
        }

        /** Overrides the light, each 0..15; pass -1 for both to use the world light. */
        public Builder brightness(int blockLight, int skyLight) {
            this.blockLight = blockLight;
            this.skyLight = skyLight;
            return this;
        }

        /** Turns the glowing outline on or off; the colour is {@code 0xRRGGBB}, or -1 for the default. */
        public Builder glowing(boolean glowing, int glowColorRgb) {
            this.glowing = glowing;
            this.glowColorRgb = glowColorRgb;
            return this;
        }

        /** Shadow radius in blocks and strength factor. */
        public Builder shadow(float radius, float strength) {
            this.shadowRadius = radius;
            this.shadowStrength = strength;
            return this;
        }

        /** Render distance multiplier; 1.0 is the default. */
        public Builder viewRange(float viewRange) {
            this.viewRange = viewRange;
            return this;
        }

        /** Culling box size in blocks; 0 leaves the client default. */
        public Builder cullingBounds(float width, float height) {
            this.width = width;
            this.height = height;
            return this;
        }

        /** Builds the immutable appearance. */
        public DisplayAppearance build() {
            return new DisplayAppearance(
                    billboard, blockLight, skyLight, glowing, glowColorRgb,
                    shadowRadius, shadowStrength, viewRange, width, height
            );
        }
    }
}
