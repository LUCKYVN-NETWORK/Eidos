package me.stella.eidos.effects.sfx.codec;

import org.jetbrains.annotations.ApiStatus;

import java.util.Objects;

/**
 * Engine-only client-mirrored native decoded Ogg Vorbis waveform matching Minecraft's
 * {@code JOrbisAudioStream} + {@code ChunkedSampleByteBuf} quantization and EOS granule trimming.
 *
 * @param pcm16Mono  mono-downmixed 16-bit signed PCM samples at native {@code sampleRate}
 * @param sampleRate native stream sample rate in Hz (typically 48,000 or 44,100)
 * @param channels   original Ogg stream channel count before mono analysis downmix
 * @param frameCount valid PCM frame count after EOS {@code granulepos} trimming
 */
@ApiStatus.Internal
public record ClientDecodedWave(
        short[] pcm16Mono,
        int sampleRate,
        int channels,
        int frameCount
) {
    public ClientDecodedWave {
        Objects.requireNonNull(pcm16Mono, "pcm16Mono cannot be null");
        if (sampleRate <= 0) {
            throw new IllegalArgumentException("sampleRate must be > 0: " + sampleRate);
        }
        if (channels < 1) {
            throw new IllegalArgumentException("channels must be >= 1: " + channels);
        }
        if (frameCount < 0 || frameCount > pcm16Mono.length) {
            throw new IllegalArgumentException("Invalid frameCount=" + frameCount + " for buffer length=" + pcm16Mono.length);
        }
    }

    /** @return approximate heap byte footprint for byte-weighted L1 cache accounting */
    public long heapBytes() {
        return (long) pcm16Mono.length * Short.BYTES + 32L;
    }

    /** @return native unpitched duration in seconds */
    public double durationSeconds() {
        return (double) frameCount / sampleRate;
    }

    /** @return normalized {@code [-1.0, 1.0]} float samples of length {@code frameCount} */
    public float[] toNormalizedFloats() {
        float[] out = new float[frameCount];
        for (int i = 0; i < frameCount; i++) {
            out[i] = pcm16Mono[i] * (1.0f / 32768.0f);
        }
        return out;
    }
}
