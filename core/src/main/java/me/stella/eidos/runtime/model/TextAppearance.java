package me.stella.eidos.runtime.model;

import net.kyori.adventure.text.Component;

import java.util.Objects;

/**
 * Immutable text display content and style.
 *
 * @param text            the text, not null; it may be multi-line and styled
 * @param lineWidth       width in pixels at which the client wraps lines; default 200
 * @param backgroundArgb  background colour as {@code 0xAARRGGBB}; default {@code 0x40000000}
 * @param opacity         text opacity as the client's signed byte; -1 (255) is fully opaque, the default
 * @param styleFlags      bit set of {@link #FLAG_SHADOW}, {@link #FLAG_SEE_THROUGH} and
 *                        {@link #FLAG_DEFAULT_BACKGROUND}
 */
public record TextAppearance(
        Component text,
        int lineWidth,
        int backgroundArgb,
        byte opacity,
        byte styleFlags
) {

    /** Style flag: draw the text with a shadow. */
    public static final byte FLAG_SHADOW = 0x01;
    /** Style flag: the text can be seen through blocks. */
    public static final byte FLAG_SEE_THROUGH = 0x02;
    /** Style flag: use the default (chat-like) background instead of {@code backgroundArgb}. */
    public static final byte FLAG_DEFAULT_BACKGROUND = 0x04;

    public TextAppearance {
        Objects.requireNonNull(text, "text cannot be null");
    }

    /**
     * Text with the defaults: line width 200, translucent black background, fully opaque, no flags.
     *
     * @param text the text, not null
     * @return the appearance
     */
    public static TextAppearance of(Component text) {
        return new TextAppearance(text, 200, 0x40000000, (byte) -1, (byte) 0);
    }

    /** Whether {@link #FLAG_SHADOW} is set. */
    public boolean hasShadow() {
        return (styleFlags & FLAG_SHADOW) != 0;
    }

    /** Whether {@link #FLAG_SEE_THROUGH} is set. */
    public boolean isSeeThrough() {
        return (styleFlags & FLAG_SEE_THROUGH) != 0;
    }

    /** Whether {@link #FLAG_DEFAULT_BACKGROUND} is set. */
    public boolean hasDefaultBackground() {
        return (styleFlags & FLAG_DEFAULT_BACKGROUND) != 0;
    }

    /** Text opacity as an unsigned 0..255 value (255 is fully opaque). */
    public int alpha() {
        return Byte.toUnsignedInt(opacity);
    }

    /**
     * A copy with {@code text} replaced, keeping line width, background, opacity and style flags.
     *
     * @param text the new text, not null
     * @return the updated appearance
     */
    public TextAppearance withText(Component text) {
        return new TextAppearance(Objects.requireNonNull(text, "text cannot be null"),
                lineWidth, backgroundArgb, opacity, styleFlags);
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
     * Starts a builder with the default style.
     *
     * @param text the text, not null
     * @return a new builder
     */
    public static Builder builder(Component text) {
        return new Builder(text);
    }

    /** Builder for {@link TextAppearance}; unset parts keep the defaults of {@link #of}. */
    public static final class Builder {
        private Component text;
        private int lineWidth = 200;
        private int backgroundArgb = 0x40000000;
        private byte opacity = (byte) -1;
        private byte styleFlags = 0;

        private Builder(Component text) {
            this.text = Objects.requireNonNull(text, "text cannot be null");
        }

        private Builder(TextAppearance current) {
            this.text = current.text;
            this.lineWidth = current.lineWidth;
            this.backgroundArgb = current.backgroundArgb;
            this.opacity = current.opacity;
            this.styleFlags = current.styleFlags;
        }

        /** Sets the text; not null. */
        public Builder text(Component text) {
            this.text = Objects.requireNonNull(text, "text cannot be null");
            return this;
        }

        /** Wrap width in pixels; values below 1 become 1. */
        public Builder lineWidth(int lineWidth) {
            this.lineWidth = Math.max(1, lineWidth);
            return this;
        }

        /** Background colour as {@code 0xAARRGGBB}. */
        public Builder backgroundArgb(int backgroundArgb) {
            this.backgroundArgb = backgroundArgb;
            return this;
        }

        /** Text opacity as the client's signed byte; -1 is fully opaque. */
        public Builder opacity(byte opacity) {
            this.opacity = opacity;
            return this;
        }

        /** Text opacity as an unsigned 0..255 value (clamped; 255 is fully opaque). */
        public Builder alpha(int alpha) {
            this.opacity = (byte) Math.max(0, Math.min(255, alpha));
            return this;
        }

        /** Sets or clears {@link #FLAG_SHADOW}. */
        public Builder shadow(boolean shadow) {
            styleFlags = shadow ? (byte) (styleFlags | FLAG_SHADOW) : (byte) (styleFlags & ~FLAG_SHADOW);
            return this;
        }

        /** Sets or clears {@link #FLAG_SEE_THROUGH}. */
        public Builder seeThrough(boolean seeThrough) {
            styleFlags = seeThrough ? (byte) (styleFlags | FLAG_SEE_THROUGH) : (byte) (styleFlags & ~FLAG_SEE_THROUGH);
            return this;
        }

        /** Sets or clears {@link #FLAG_DEFAULT_BACKGROUND}. */
        public Builder defaultBackground(boolean defaultBg) {
            styleFlags = defaultBg ? (byte) (styleFlags | FLAG_DEFAULT_BACKGROUND) : (byte) (styleFlags & ~FLAG_DEFAULT_BACKGROUND);
            return this;
        }

        /** Builds the immutable appearance. */
        public TextAppearance build() {
            return new TextAppearance(text, lineWidth, backgroundArgb, opacity, styleFlags);
        }
    }
}
