package me.stella.eidos.runtime.model;

import net.kyori.adventure.text.Component;

import java.util.Objects;

/**
 * Immutable TextDisplay appearance configuration.
 */
public record TextAppearance(
        Component text,
        int lineWidth,
        int backgroundArgb,
        byte opacity,
        byte styleFlags
) {

    public static final byte FLAG_SHADOW = 0x01;
    public static final byte FLAG_SEE_THROUGH = 0x02;
    public static final byte FLAG_DEFAULT_BACKGROUND = 0x04;

    public TextAppearance {
        Objects.requireNonNull(text, "text cannot be null");
    }

    public static TextAppearance of(Component text) {
        return new TextAppearance(text, 200, 0x40000000, (byte) -1, (byte) 0);
    }

    public static Builder builder(Component text) {
        return new Builder(text);
    }

    public static final class Builder {
        private Component text;
        private int lineWidth = 200;
        private int backgroundArgb = 0x40000000;
        private byte opacity = (byte) -1;
        private byte styleFlags = 0;

        private Builder(Component text) {
            this.text = Objects.requireNonNull(text, "text cannot be null");
        }

        public Builder text(Component text) {
            this.text = Objects.requireNonNull(text, "text cannot be null");
            return this;
        }

        public Builder lineWidth(int lineWidth) {
            this.lineWidth = Math.max(1, lineWidth);
            return this;
        }

        public Builder backgroundArgb(int backgroundArgb) {
            this.backgroundArgb = backgroundArgb;
            return this;
        }

        public Builder opacity(byte opacity) {
            this.opacity = opacity;
            return this;
        }

        public Builder shadow(boolean shadow) {
            styleFlags = shadow ? (byte) (styleFlags | FLAG_SHADOW) : (byte) (styleFlags & ~FLAG_SHADOW);
            return this;
        }

        public Builder seeThrough(boolean seeThrough) {
            styleFlags = seeThrough ? (byte) (styleFlags | FLAG_SEE_THROUGH) : (byte) (styleFlags & ~FLAG_SEE_THROUGH);
            return this;
        }

        public Builder defaultBackground(boolean defaultBg) {
            styleFlags = defaultBg ? (byte) (styleFlags | FLAG_DEFAULT_BACKGROUND) : (byte) (styleFlags & ~FLAG_DEFAULT_BACKGROUND);
            return this;
        }

        public TextAppearance build() {
            return new TextAppearance(text, lineWidth, backgroundArgb, opacity, styleFlags);
        }
    }
}
