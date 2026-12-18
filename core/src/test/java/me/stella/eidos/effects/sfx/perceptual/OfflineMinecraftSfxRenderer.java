package me.stella.eidos.effects.sfx.perceptual;

import me.stella.eidos.effects.sfx.codec.AudioFileDecoder;
import me.stella.eidos.effects.sfx.codec.PcmAudio;
import me.stella.eidos.effects.sfx.codec.PcmNormalizer;
import me.stella.eidos.effects.sfx.dsp.CompiledSfx;
import me.stella.eidos.effects.sfx.dsp.SfxInstrument;
import me.stella.eidos.effects.sfx.dsp.SfxInstrumentPalette;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.SplittableRandom;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Deterministic 24 kHz mono offline proxy renderer simulating vanilla Minecraft note-block voices for
 * perceptual verification and spectrogram comparison. Optionally loads real {@code .ogg} samples from
 * {@code -Deidos.sfx.assets=<dir>} when present.
 */
public final class OfflineMinecraftSfxRenderer {

    public static final int SAMPLE_RATE = PcmNormalizer.CANONICAL_SAMPLE_RATE;
    private static final Map<String, float[]> ASSET_CACHE = new ConcurrentHashMap<>();

    private OfflineMinecraftSfxRenderer() {
    }

    public static float[] render(CompiledSfx compiled) {
        return render(compiled, 0.0f, 1.0f);
    }

    public static float[] render(CompiledSfx compiled, float pitchShiftSemitones, float volumeScale) {
        int tailSamples = (int) Math.round(SAMPLE_RATE * 0.90d);
        int baseSamples = (int) Math.ceil((compiled.durationMillis() * SAMPLE_RATE) / 1000.0d);
        int tickHorizon = (int) Math.ceil(((compiled.tickCount() * CompiledSfx.TICK_MILLIS) * SAMPLE_RATE) / 1000.0d);
        int totalSamples = Math.max(SAMPLE_RATE / 4, Math.max(baseSamples, tickHorizon) + tailSamples);
        double[] mix = new double[totalSamples];

        double shiftRatio = pitchShiftSemitones == 0.0f ? 1.0d : Math.pow(2.0d, pitchShiftSemitones / 12.0d);
        SfxInstrumentPalette palette = compiled.palette();

        for (int t = 0; t < compiled.tickCount(); t++) {
            int startSample = (int) Math.round((t * CompiledSfx.TICK_MILLIS * SAMPLE_RATE) / 1000.0d);
            int start = compiled.tickStart(t);
            int end = compiled.tickEnd(t);
            for (int v = start; v < end; v++) {
                SfxInstrument inst = compiled.instrument(v);
                float pitch = compiled.pitch(v);
                if (pitchShiftSemitones != 0.0f && inst.role() == SfxInstrument.Role.TONAL) {
                    double targetHz = compiled.baseFreqHz(v) * shiftRatio;
                    SfxInstrument revoiced = palette.selectTonal(targetHz, compiled.brightness(v));
                    if (revoiced == null) {
                        continue;
                    }
                    inst = revoiced;
                    pitch = revoiced.pitchForFrequency(targetHz);
                }
                double vol = Math.min(1.0d, compiled.volume(v) * Math.max(0.0d, volumeScale));
                if (vol <= 0.0d) {
                    continue;
                }
                renderVoiceInto(mix, startSample, inst, pitch, vol, compiled.seed(v));
            }
        }

        float[] out = new float[totalSamples];
        double peak = 0.0d;
        for (double s : mix) {
            peak = Math.max(peak, Math.abs(s));
        }
        double norm = peak > 0.98d ? (0.98d / peak) : 1.0d;
        for (int i = 0; i < totalSamples; i++) {
            out[i] = (float) Math.max(-1.0d, Math.min(1.0d, mix[i] * norm));
        }
        return out;
    }

    private static void renderVoiceInto(double[] mix,
                                        int startSample,
                                        SfxInstrument inst,
                                        float pitch,
                                        double volume,
                                        long seed) {
        float[] asset = tryLoadAsset(inst.soundKey());
        if (asset != null && asset.length > 0) {
            int outLen = (int) Math.floor(asset.length / pitch);
            int end = Math.min(mix.length, startSample + outLen);
            for (int i = startSample; i < end; i++) {
                double srcPos = (i - startSample) * (double) pitch;
                int idx = (int) srcPos;
                double frac = srcPos - idx;
                double s0 = asset[Math.min(asset.length - 1, idx)];
                double s1 = asset[Math.min(asset.length - 1, idx + 1)];
                mix[i] += (s0 + (s1 - s0) * frac) * volume;
            }
            return;
        }

        double freqHz = inst.baseFrequencyHz() * pitch;
        double decayMs = inst.effectiveDecayMillis(pitch);
        int voiceLen = Math.min(mix.length - startSample,
                Math.max(120, (int) Math.round((decayMs * 3.0d * SAMPLE_RATE) / 1000.0d)));
        if (voiceLen <= 0) {
            return;
        }

        String key = inst.soundKey();
        SplittableRandom rng = new SplittableRandom(seed ^ 0x9E3779B97F4A7C15L);
        if (key.endsWith(".harp")) {
            synthKarplusStrong(mix, startSample, voiceLen, freqHz, volume, decayMs, 0.996d, 0.50d, 0.15d, rng);
        } else if (key.endsWith(".guitar")) {
            synthKarplusStrong(mix, startSample, voiceLen, freqHz, volume, decayMs, 0.994d, 0.62d, 0.25d, rng);
        } else if (key.endsWith(".bass")) {
            synthKarplusStrong(mix, startSample, voiceLen, freqHz, volume, decayMs, 0.993d, 0.78d, 0.45d, rng);
        } else if (key.endsWith(".bit")) {
            synthBitSquare(mix, startSample, voiceLen, freqHz, volume, decayMs);
        } else if (key.endsWith(".flute")) {
            synthFlute(mix, startSample, voiceLen, freqHz, volume, decayMs, rng);
        } else if (key.endsWith(".chime")) {
            synthChimeBell(mix, startSample, voiceLen, freqHz, volume, decayMs);
        } else if (key.endsWith(".basedrum")) {
            synthBasedrum(mix, startSample, voiceLen, freqHz, volume, decayMs, rng);
        } else if (key.endsWith(".snare")) {
            synthSnare(mix, startSample, voiceLen, freqHz, volume, decayMs, rng);
        } else if (key.endsWith(".hat")) {
            synthHat(mix, startSample, voiceLen, freqHz, volume, decayMs, rng);
        } else {
            synthFlute(mix, startSample, voiceLen, freqHz, volume, decayMs, rng);
        }
    }

    private static void synthKarplusStrong(double[] mix,
                                           int start,
                                           int len,
                                           double freqHz,
                                           double volume,
                                           double decayMs,
                                           double loopGain,
                                           double lowpassWeight,
                                           double bodySineMix,
                                           SplittableRandom rng) {
        int delayLen = Math.max(4, (int) Math.round(SAMPLE_RATE / Math.max(25.0d, freqHz)));
        double[] ring = new double[delayLen];
        for (int i = 0; i < delayLen; i++) {
            double phase = (2.0d * Math.PI * i) / delayLen;
            ring[i] = 0.55d * (rng.nextDouble() * 2.0d - 1.0d) + 0.45d * Math.sin(phase);
        }
        double tauSamples = Math.max(200.0d, (decayMs * SAMPLE_RATE) / 1000.0d);
        int cursor = 0;
        double prev = ring[delayLen - 1];
        for (int n = 0; n < len; n++) {
            double cur = ring[cursor];
            double filtered = (lowpassWeight * cur + (1.0d - lowpassWeight) * prev) * loopGain;
            ring[cursor] = filtered;
            prev = cur;
            cursor = (cursor + 1) % delayLen;

            double env = Math.exp(-n / tauSamples);
            double attack = Math.min(1.0d, n / 48.0d);
            double body = Math.sin(2.0d * Math.PI * freqHz * n / SAMPLE_RATE);
            double sample = ((1.0d - bodySineMix) * cur + bodySineMix * body) * env * attack;
            mix[start + n] += sample * volume * 0.85d;
        }
    }

    private static void synthBitSquare(double[] mix,
                                       int start,
                                       int len,
                                       double freqHz,
                                       double volume,
                                       double decayMs) {
        double tauSamples = Math.max(200.0d, (decayMs * 0.85d * SAMPLE_RATE) / 1000.0d);
        double nyquist = SAMPLE_RATE * 0.46d;
        for (int n = 0; n < len; n++) {
            double t = (double) n / SAMPLE_RATE;
            double val = 0.0d;
            for (int h = 1; h <= 9; h += 2) {
                if (freqHz * h >= nyquist) {
                    break;
                }
                val += Math.sin(2.0d * Math.PI * freqHz * h * t) / h;
            }
            double env = Math.exp(-n / tauSamples);
            double attack = Math.min(1.0d, n / 24.0d);
            mix[start + n] += val * (4.0d / Math.PI) * 0.65d * env * attack * volume;
        }
    }

    private static void synthFlute(double[] mix,
                                   int start,
                                   int len,
                                   double freqHz,
                                   double volume,
                                   double decayMs,
                                   SplittableRandom rng) {
        double tauSamples = Math.max(300.0d, (decayMs * 1.1d * SAMPLE_RATE) / 1000.0d);
        double attackSamples = SAMPLE_RATE * 0.025d;
        for (int n = 0; n < len; n++) {
            double t = (double) n / SAMPLE_RATE;
            double vib = 1.0d + 0.003d * Math.sin(2.0d * Math.PI * 5.2d * t);
            double tone = 0.82d * Math.sin(2.0d * Math.PI * freqHz * vib * t)
                    + 0.14d * Math.sin(4.0d * Math.PI * freqHz * vib * t)
                    + 0.04d * Math.sin(6.0d * Math.PI * freqHz * vib * t);
            double breathEnv = Math.exp(-n / (SAMPLE_RATE * 0.035d));
            double breath = (rng.nextDouble() * 2.0d - 1.0d) * 0.12d * breathEnv;
            double attack = Math.min(1.0d, n / attackSamples);
            double env = Math.exp(-n / tauSamples);
            mix[start + n] += (tone + breath) * attack * env * volume * 0.85d;
        }
    }

    private static void synthChimeBell(double[] mix,
                                       int start,
                                       int len,
                                       double freqHz,
                                       double volume,
                                       double decayMs) {
        double tauMain = Math.max(300.0d, (decayMs * 1.2d * SAMPLE_RATE) / 1000.0d);
        double tauMod = Math.max(150.0d, (decayMs * 0.45d * SAMPLE_RATE) / 1000.0d);
        double nyquist = SAMPLE_RATE * 0.46d;
        for (int n = 0; n < len; n++) {
            double t = (double) n / SAMPLE_RATE;
            double modIndex = 1.6d * Math.exp(-n / tauMod);
            double carrier = Math.sin(2.0d * Math.PI * freqHz * t
                    + modIndex * Math.sin(2.0d * Math.PI * freqHz * 2.0d * t));
            double bell2 = freqHz * 2.756d < nyquist
                    ? 0.25d * Math.sin(2.0d * Math.PI * freqHz * 2.756d * t) * Math.exp(-n / tauMod)
                    : 0.0d;
            double env = Math.exp(-n / tauMain);
            double attack = Math.min(1.0d, n / 24.0d);
            mix[start + n] += (0.80d * carrier * env + bell2) * attack * volume * 0.8d;
        }
    }

    private static void synthBasedrum(double[] mix,
                                      int start,
                                      int len,
                                      double freqHz,
                                      double volume,
                                      double decayMs,
                                      SplittableRandom rng) {
        double tauBody = Math.max(120.0d, (decayMs * 0.65d * SAMPLE_RATE) / 1000.0d);
        double phase = 0.0d;
        double fStart = Math.max(90.0d, freqHz * 2.3d);
        double fEnd = Math.max(38.0d, freqHz * 0.65d);
        for (int n = 0; n < len; n++) {
            double t = (double) n / SAMPLE_RATE;
            double sweep = fEnd + (fStart - fEnd) * Math.exp(-t / 0.025d);
            phase += (2.0d * Math.PI * sweep) / SAMPLE_RATE;
            double click = (rng.nextDouble() * 2.0d - 1.0d) * Math.exp(-t / 0.004d) * 0.35d;
            double env = Math.exp(-n / tauBody);
            mix[start + n] += (Math.sin(phase) * env + click) * volume * 0.90d;
        }
    }

    private static void synthSnare(double[] mix,
                                   int start,
                                   int len,
                                   double freqHz,
                                   double volume,
                                   double decayMs,
                                   SplittableRandom rng) {
        double tauNoise = Math.max(100.0d, (decayMs * 0.55d * SAMPLE_RATE) / 1000.0d);
        double tauBody = Math.max(80.0d, (decayMs * 0.30d * SAMPLE_RATE) / 1000.0d);
        double lp = 0.0d;
        double prev = 0.0d;
        double bodyFreq = Math.max(140.0d, Math.min(260.0d, freqHz * 0.22d));
        for (int n = 0; n < len; n++) {
            double raw = rng.nextDouble() * 2.0d - 1.0d;
            double hp = raw - prev;
            prev = raw;
            lp = lp * 0.45d + hp * 0.55d;
            double noise = lp * Math.exp(-n / tauNoise);
            double body = Math.sin(2.0d * Math.PI * bodyFreq * n / SAMPLE_RATE) * Math.exp(-n / tauBody);
            mix[start + n] += (0.72d * noise + 0.35d * body) * volume * 0.85d;
        }
    }

    private static void synthHat(double[] mix,
                                 int start,
                                 int len,
                                 double freqHz,
                                 double volume,
                                 double decayMs,
                                 SplittableRandom rng) {
        double tau = Math.max(80.0d, (decayMs * 0.45d * SAMPLE_RATE) / 1000.0d);
        double prev1 = 0.0d;
        double prev2 = 0.0d;
        for (int n = 0; n < len; n++) {
            double raw = rng.nextDouble() * 2.0d - 1.0d;
            double hp1 = raw - prev1;
            prev1 = raw;
            double hp2 = hp1 - prev2;
            prev2 = hp1;
            double metallic = Math.sin(2.0d * Math.PI * Math.min(9000.0d, freqHz) * n / SAMPLE_RATE) * 0.15d;
            double env = Math.exp(-n / tau);
            mix[start + n] += (hp2 * 0.45d + metallic) * env * volume * 0.80d;
        }
    }

    private static float[] tryLoadAsset(String soundKey) {
        String rootProp = System.getProperty("eidos.sfx.assets");
        if (rootProp == null || rootProp.isBlank()) {
            return null;
        }
        return ASSET_CACHE.computeIfAbsent(soundKey, key -> {
            Path root = Path.of(rootProp);
            String shortName = key.substring(key.lastIndexOf('.') + 1) + ".ogg";
            Path[] candidates = new Path[]{
                    root.resolve("note").resolve(shortName),
                    root.resolve("minecraft/sounds/note").resolve(shortName),
                    root.resolve(shortName)
            };
            for (Path candidate : candidates) {
                if (Files.isRegularFile(candidate)) {
                    try {
                        PcmAudio decoded = AudioFileDecoder.decode(candidate, 4 * 1024 * 1024L, 10_000L, () -> false, null);
                        return PcmNormalizer.toCanonical(decoded, () -> false).samples();
                    } catch (IOException ignored) {
                    }
                }
            }
            return new float[0];
        });
    }

    public static void writeWav16(Path path, float[] samples, int sampleRate) throws IOException {
        Files.createDirectories(path.getParent());
        int dataSize = samples.length * 2;
        ByteBuffer buf = ByteBuffer.allocate(44 + dataSize).order(ByteOrder.LITTLE_ENDIAN);
        buf.put(new byte[]{'R', 'I', 'F', 'F'});
        buf.putInt(36 + dataSize);
        buf.put(new byte[]{'W', 'A', 'V', 'E'});
        buf.put(new byte[]{'f', 'm', 't', ' '});
        buf.putInt(16);
        buf.putShort((short) 1);
        buf.putShort((short) 1);
        buf.putInt(sampleRate);
        buf.putInt(sampleRate * 2);
        buf.putShort((short) 2);
        buf.putShort((short) 16);
        buf.put(new byte[]{'d', 'a', 't', 'a'});
        buf.putInt(dataSize);
        for (float s : samples) {
            float clamped = Float.isFinite(s) ? Math.max(-1.0f, Math.min(1.0f, s)) : 0.0f;
            short pcm = (short) Math.round(clamped * 32767.0f);
            buf.putShort(pcm);
        }
        Files.write(path, buf.array());
    }
}
