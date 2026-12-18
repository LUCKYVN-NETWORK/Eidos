package me.stella.eidos.effects.sfx.dsp;

import org.jetbrains.annotations.ApiStatus;

import java.util.Objects;

/**
 * Engine-only descriptor for one vanilla Minecraft SFX entry in the synthesis palette.
 */
@ApiStatus.Internal
public record SfxInstrument(
        byte index,
        String soundKey,
        Role role,
        double baseFrequencyHz,
        double minFrequencyHz,
        double maxFrequencyHz,
        int nominalDecayMillis,
        float gainCompensation,
        float brightnessPreference
) {

    public enum Role {
        TONAL,
        PERCUSSIVE_LOW,
        PERCUSSIVE_MID,
        PERCUSSIVE_HIGH
    }

    public static final float MIN_CLIENT_PITCH = 0.5f;
    public static final float MAX_CLIENT_PITCH = 2.0f;

    public SfxInstrument {
        Objects.requireNonNull(soundKey, "soundKey cannot be null");
        Objects.requireNonNull(role, "role cannot be null");
        if (baseFrequencyHz <= 0.0d || minFrequencyHz <= 0.0d || maxFrequencyHz < minFrequencyHz) {
            throw new IllegalArgumentException("Invalid frequency range for " + soundKey);
        }
        nominalDecayMillis = Math.max(50, nominalDecayMillis);
    }

    /** Returns {@code true} if {@code freqHz} falls within this instrument's [0.5, 2.0] pitch multiplier span. */
    public boolean supportsFrequency(double freqHz) {
        return freqHz >= minFrequencyHz * 0.985d && freqHz <= maxFrequencyHz * 1.015d;
    }

    /** Converts {@code freqHz} to a clamped Minecraft client pitch multiplier in {@code [0.5, 2.0]}. */
    public float pitchForFrequency(double freqHz) {
        double raw = freqHz / baseFrequencyHz;
        return (float) Math.max(MIN_CLIENT_PITCH, Math.min(MAX_CLIENT_PITCH, raw));
    }

    /** Wall-clock decay constant in milliseconds, shortened proportionally by playback speed ({@code pitch}). */
    public double effectiveDecayMillis(float pitch) {
        return nominalDecayMillis / Math.max(0.5d, pitch);
    }
}
