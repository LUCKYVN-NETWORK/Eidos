package me.stella.eidos.effects.sfx.codec;

import org.jetbrains.annotations.ApiStatus;

import java.util.Objects;

/**
 * Engine-only immutable mono PCM audio buffer normalized to {@code [-1.0, 1.0]}.
 */
@ApiStatus.Internal
public record PcmAudio(float[] samples, int sampleRate) {

    public PcmAudio {
        Objects.requireNonNull(samples, "samples cannot be null");
        if (sampleRate <= 0) {
            throw new IllegalArgumentException("sampleRate must be > 0: " + sampleRate);
        }
    }

    /** @return duration of this buffer in milliseconds */
    public long durationMillis() {
        return (samples.length * 1000L) / sampleRate;
    }

    /** @return maximum absolute sample amplitude */
    public float peakAmplitude() {
        float peak = 0.0f;
        for (float sample : samples) {
            float abs = Math.abs(sample);
            if (abs > peak) {
                peak = abs;
            }
        }
        return peak;
    }
}
