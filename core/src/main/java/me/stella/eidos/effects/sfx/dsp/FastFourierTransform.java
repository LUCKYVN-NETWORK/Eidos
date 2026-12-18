package me.stella.eidos.effects.sfx.dsp;

import org.jetbrains.annotations.ApiStatus;

/**
 * Engine-only iterative radix-2 Cooley-Tukey FFT, windowing, and decimation helpers.
 */
@ApiStatus.Internal
public final class FastFourierTransform {

    private FastFourierTransform() {
    }

    /**
     * Computes an in-place radix-2 complex FFT. {@code real.length} must be a power of 2 and match {@code imag.length}.
     */
    public static void fft(double[] real, double[] imag) {
        int n = real.length;
        if (n == 0 || (n & (n - 1)) != 0 || imag.length != n) {
            throw new IllegalArgumentException("FFT length must be a matching power of 2: " + n);
        }
        int shift = Integer.numberOfLeadingZeros(n) + 1;
        for (int i = 0; i < n; i++) {
            int j = Integer.reverse(i) >>> shift;
            if (j > i) {
                double tr = real[i];
                real[i] = real[j];
                real[j] = tr;
                double ti = imag[i];
                imag[i] = imag[j];
                imag[j] = ti;
            }
        }

        for (int size = 2; size <= n; size <<= 1) {
            int half = size >>> 1;
            double angleStep = -2.0d * Math.PI / size;
            double wStepReal = Math.cos(angleStep);
            double wStepImag = Math.sin(angleStep);

            for (int start = 0; start < n; start += size) {
                double wReal = 1.0d;
                double wImag = 0.0d;
                for (int k = 0; k < half; k++) {
                    int evenIdx = start + k;
                    int oddIdx = evenIdx + half;
                    double oddR = real[oddIdx];
                    double oddI = imag[oddIdx];
                    double tReal = wReal * oddR - wImag * oddI;
                    double tImag = wReal * oddI + wImag * oddR;

                    real[oddIdx] = real[evenIdx] - tReal;
                    imag[oddIdx] = imag[evenIdx] - tImag;
                    real[evenIdx] += tReal;
                    imag[evenIdx] += tImag;

                    double nextWReal = wReal * wStepReal - wImag * wStepImag;
                    wImag = wReal * wStepImag + wImag * wStepReal;
                    wReal = nextWReal;
                }
            }
        }
    }

    /** Computes a periodic Hann window of length {@code n}. */
    public static double[] hannWindow(int n) {
        double[] win = new double[n];
        for (int i = 0; i < n; i++) {
            win[i] = 0.5d * (1.0d - Math.cos((2.0d * Math.PI * i) / n));
        }
        return win;
    }

    /**
     * Anti-alias lowpass filters and decimates {@code mono} by {@code factor} (e.g., 24 kHz -> 6 kHz with factor=4).
     */
    public static float[] decimate(float[] mono, int factor) {
        if (factor <= 1 || mono.length == 0) {
            return mono;
        }
        int halfTaps = factor * 4;
        double cutoff = 0.85d / factor;
        double[] kernel = new double[halfTaps * 2 + 1];
        double sum = 0.0d;
        for (int k = -halfTaps; k <= halfTaps; k++) {
            double sinc = k == 0 ? 1.0d : Math.sin(Math.PI * k * cutoff) / (Math.PI * k * cutoff);
            double u = ((double) (k + halfTaps)) / (2 * halfTaps);
            double blackman = 0.42d - 0.5d * Math.cos(2.0d * Math.PI * u) + 0.08d * Math.cos(4.0d * Math.PI * u);
            double w = sinc * blackman;
            kernel[k + halfTaps] = w;
            sum += w;
        }
        for (int i = 0; i < kernel.length; i++) {
            kernel[i] /= sum;
        }

        int outLen = Math.max(1, (mono.length + factor - 1) / factor);
        float[] out = new float[outLen];
        for (int i = 0; i < outLen; i++) {
            int center = i * factor;
            double acc = 0.0d;
            for (int k = -halfTaps; k <= halfTaps; k++) {
                int idx = center + k;
                if (idx >= 0 && idx < mono.length) {
                    acc += mono[idx] * kernel[k + halfTaps];
                }
            }
            out[i] = (float) acc;
        }
        return out;
    }
}
