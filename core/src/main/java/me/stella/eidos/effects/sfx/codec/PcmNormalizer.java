package me.stella.eidos.effects.sfx.codec;

import org.jetbrains.annotations.ApiStatus;

import java.util.concurrent.CancellationException;
import java.util.function.BooleanSupplier;

/**
 * Engine-only PCM normalization: anti-phase stereo downmix, 20 Hz DC removal, and Blackman-windowed-sinc
 * anti-aliased resampling to {@value #CANONICAL_SAMPLE_RATE} Hz.
 */
@ApiStatus.Internal
public final class PcmNormalizer {

    public static final int CANONICAL_SAMPLE_RATE = 24_000;
    private static final int SINC_HALF_TAPS = 12;

    private PcmNormalizer() {
    }

    /**
     * Downmixes stereo channels to mono while guarding against anti-phase cancellation: if side energy
     * strongly dominates mid energy, the louder single channel is kept instead of summing to silence.
     */
    public static float[] downmixStereo(float[] left, float[] right, int length) {
        if (length <= 0) {
            return new float[0];
        }
        double midEnergy = 0.0d;
        double sideEnergy = 0.0d;
        double leftEnergy = 0.0d;
        double rightEnergy = 0.0d;
        for (int i = 0; i < length; i++) {
            double l = sanitize(left[i]);
            double r = sanitize(right[i]);
            double mid = 0.5d * (l + r);
            double side = 0.5d * (l - r);
            midEnergy += mid * mid;
            sideEnergy += side * side;
            leftEnergy += l * l;
            rightEnergy += r * r;
        }
        float[] mono = new float[length];
        if (sideEnergy > Math.max(1e-9d, midEnergy * 2.5d)) {
            float[] chosen = leftEnergy >= rightEnergy ? left : right;
            for (int i = 0; i < length; i++) {
                mono[i] = sanitize(chosen[i]);
            }
            return mono;
        }
        for (int i = 0; i < length; i++) {
            mono[i] = 0.5f * (sanitize(left[i]) + sanitize(right[i]));
        }
        return mono;
    }

    /**
     * Removes sub-20 Hz DC offset and resamples to {@value #CANONICAL_SAMPLE_RATE} Hz.
     */
    public static PcmAudio toCanonical(PcmAudio input, BooleanSupplier cancelled) {
        checkCancelled(cancelled);
        if (input.samples().length == 0) {
            return new PcmAudio(new float[0], CANONICAL_SAMPLE_RATE);
        }
        float[] filtered = dcBlock(input.samples(), input.sampleRate(), cancelled);
        if (input.sampleRate() == CANONICAL_SAMPLE_RATE) {
            return new PcmAudio(filtered, CANONICAL_SAMPLE_RATE);
        }
        float[] resampled = resampleSinc(filtered, input.sampleRate(), CANONICAL_SAMPLE_RATE, cancelled);
        return new PcmAudio(resampled, CANONICAL_SAMPLE_RATE);
    }

    static float[] dcBlock(float[] samples, int sampleRate, BooleanSupplier cancelled) {
        int n = samples.length;
        float[] out = new float[n];
        double r = Math.max(0.90d, Math.min(0.999d, 1.0d - (2.0d * Math.PI * 20.0d / sampleRate)));
        double prevIn = 0.0d;
        double prevOut = 0.0d;
        for (int i = 0; i < n; i++) {
            if ((i & 4095) == 0) {
                checkCancelled(cancelled);
            }
            double x = sanitize(samples[i]);
            double y = x - prevIn + r * prevOut;
            prevIn = x;
            prevOut = y;
            out[i] = (float) Math.max(-1.0d, Math.min(1.0d, y));
        }
        return out;
    }

    static float[] resampleSinc(float[] input, int srcRate, int dstRate, BooleanSupplier cancelled) {
        int inLen = input.length;
        if (inLen == 0 || srcRate == dstRate) {
            return input.clone();
        }
        int outLen = Math.max(1, (int) Math.round(inLen * ((double) dstRate / srcRate)));
        float[] out = new float[outLen];
        double ratio = (double) srcRate / dstRate;
        double cutoff = srcRate > dstRate ? ((double) dstRate / srcRate) * 0.92d : 0.96d;
        int halfWidth = (int) Math.ceil(SINC_HALF_TAPS / cutoff);

        for (int i = 0; i < outLen; i++) {
            if ((i & 2047) == 0) {
                checkCancelled(cancelled);
            }
            double center = i * ratio;
            int centerIdx = (int) Math.floor(center);
            int start = Math.max(0, centerIdx - halfWidth);
            int end = Math.min(inLen - 1, centerIdx + halfWidth);
            double acc = 0.0d;
            double norm = 0.0d;
            for (int k = start; k <= end; k++) {
                double dx = k - center;
                double arg = dx * cutoff;
                double sinc = Math.abs(arg) < 1e-8d
                        ? 1.0d
                        : Math.sin(Math.PI * arg) / (Math.PI * arg);
                double u = (dx / halfWidth + 1.0d) * 0.5d;
                double win = 0.42d - 0.5d * Math.cos(2.0d * Math.PI * u) + 0.08d * Math.cos(4.0d * Math.PI * u);
                double weight = sinc * win;
                acc += input[k] * weight;
                norm += weight;
            }
            double sample = norm > 1e-9d ? acc / norm : 0.0d;
            out[i] = (float) Math.max(-1.0d, Math.min(1.0d, sample));
        }
        return out;
    }

    static float sanitize(float v) {
        if (!Float.isFinite(v)) {
            return 0.0f;
        }
        return Math.max(-1.0f, Math.min(1.0f, v));
    }

    private static void checkCancelled(BooleanSupplier cancelled) {
        if (cancelled != null && cancelled.getAsBoolean()) {
            throw new CancellationException("SFX compilation cancelled");
        }
    }
}
