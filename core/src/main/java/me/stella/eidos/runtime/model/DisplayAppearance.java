package me.stella.eidos.runtime.model;

import java.util.Objects;

/**
 * Immutable Display entity visual appearance settings.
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

    public enum Billboard {
        FIXED((byte) 0),
        VERTICAL((byte) 1),
        HORIZONTAL((byte) 2),
        CENTER((byte) 3);

        private final byte id;

        Billboard(byte id) {
            this.id = id;
        }

        public byte id() {
            return id;
        }
    }

    public static final DisplayAppearance DEFAULT = new DisplayAppearance(
            Billboard.FIXED, -1, -1, false, -1, 0.0f, 1.0f, 1.0f, 0.0f, 0.0f
    );

    public DisplayAppearance {
        Objects.requireNonNull(billboard, "billboard cannot be null");
    }

    public int packedBrightness() {
        if (blockLight < 0 && skyLight < 0) {
            return -1;
        }
        int b = Math.max(0, Math.min(15, blockLight));
        int s = Math.max(0, Math.min(15, skyLight));
        return (b << 4) | (s << 20);
    }

    public static Builder builder() {
        return new Builder();
    }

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

        public Builder billboard(Billboard billboard) {
            this.billboard = Objects.requireNonNull(billboard, "billboard");
            return this;
        }

        public Builder brightness(int blockLight, int skyLight) {
            this.blockLight = blockLight;
            this.skyLight = skyLight;
            return this;
        }

        public Builder glowing(boolean glowing, int glowColorRgb) {
            this.glowing = glowing;
            this.glowColorRgb = glowColorRgb;
            return this;
        }

        public Builder shadow(float radius, float strength) {
            this.shadowRadius = radius;
            this.shadowStrength = strength;
            return this;
        }

        public Builder viewRange(float viewRange) {
            this.viewRange = viewRange;
            return this;
        }

        public Builder cullingBounds(float width, float height) {
            this.width = width;
            this.height = height;
            return this;
        }

        public DisplayAppearance build() {
            return new DisplayAppearance(
                    billboard, blockLight, skyLight, glowing, glowColorRgb,
                    shadowRadius, shadowStrength, viewRange, width, height
            );
        }
    }
}
