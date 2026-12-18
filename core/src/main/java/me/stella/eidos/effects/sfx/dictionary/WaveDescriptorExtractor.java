package me.stella.eidos.effects.sfx.dictionary;

import me.stella.eidos.effects.sfx.codec.ClientDecodedWave;
import me.stella.eidos.effects.sfx.dsp.FastFourierTransform;
import org.jetbrains.annotations.ApiStatus;

import java.util.Objects;

/**
 * Deterministic fixed-order acoustic descriptor extractor producing quantized {@code DESC} features
 * for {@code .esdx} dictionaries and target audio segments.
 * <p>
 * Uses strictly sequential {@code double} arithmetic (no parallel reductions or {@code Math.fma}) so outputs
 * are bit-reproducible across CPU architectures and JVMs.
 */
@ApiStatus.Internal
public final class WaveDescriptorExtractor {

    private static final int ANALYSIS_RATE = ClientSoundMirror.DEFAULT_ANALYSIS_SAMPLE_RATE; // 24,000 Hz
    private static final int HOP_SAMPLES = 240; // 10 ms
    private static final int FFT_SIZE = 2048;
    private static final double[] HANN = FastFourierTransform.hannWindow(FFT_SIZE);
    private static final double EPS = 1e-12d;

    private WaveDescriptorExtractor() {
    }

    /**
     * Extracted acoustic descriptors and waveform summary metrics for one sound wave or target segment.
     */
    public record ExtractedDescriptor(
            byte[] pitchInvariant32,
            float logCentroid,
            float logF0,
            float durationMs,
            float attackMs,
            float t20Ms,
            byte[] spectrum64,
            byte[] headEnv256,
            byte[] fullEnv32,
            float peak,
            float rmsDb,
            float f0Confidence,
            float flatness,
            float hnr
    ) {
    }

    /**
     * Extracts descriptors from a native {@link ClientDecodedWave}, resampling to 24 kHz in one pass via
     * {@link ClientSoundMirror}.
     */
    public static ExtractedDescriptor extract(ClientDecodedWave wave) {
        Objects.requireNonNull(wave, "wave cannot be null");
        float nativePeak = 0.0f;
        double nativeSumSq = 0.0d;
        short[] pcm = wave.pcm16Mono();
        int n = wave.frameCount();
        for (int i = 0; i < n; i++) {
            float s = pcm[i] * (1.0f / 32768.0f);
            float abs = Math.abs(s);
            if (abs > nativePeak) {
                nativePeak = abs;
            }
            nativeSumSq += (double) s * (double) s;
        }
        float nativeRmsDb = (float) (20.0d * Math.log10(Math.max(EPS, Math.sqrt(nativeSumSq / Math.max(1, n)))));
        float nativeDurationMs = (float) ((n * 1000.0d) / wave.sampleRate());
        float[] samples24k = ClientSoundMirror.resample(
                wave, 1.0f, ANALYSIS_RATE, ClientSoundMirror.ResampleMode.KAISER_SINC);
        return extractFrom24k(samples24k, nativePeak, nativeRmsDb, nativeDurationMs);
    }

    /**
     * Extracts descriptors directly from canonical 24,000 Hz mono float samples.
     */
    public static ExtractedDescriptor extractFrom24k(float[] samples24k) {
        Objects.requireNonNull(samples24k, "samples24k cannot be null");
        float peak = 0.0f;
        double sumSq = 0.0d;
        for (float s : samples24k) {
            float clean = Float.isFinite(s) ? s : 0.0f;
            float abs = Math.abs(clean);
            if (abs > peak) {
                peak = abs;
            }
            sumSq += (double) clean * (double) clean;
        }
        float rmsDb = (float) (20.0d * Math.log10(Math.max(EPS, Math.sqrt(sumSq / Math.max(1, samples24k.length)))));
        float durationMs = (float) ((samples24k.length * 1000.0d) / ANALYSIS_RATE);
        return extractFrom24k(samples24k, peak, rmsDb, durationMs);
    }

    private static ExtractedDescriptor extractFrom24k(float[] samples,
                                                      float reportedPeak,
                                                      float reportedRmsDb,
                                                      float reportedDurationMs) {
        int n = samples.length;
        if (n == 0) {
            return new ExtractedDescriptor(
                    new byte[EsdxFormat.PITCH_INVARIANT_BYTES],
                    0.0f, 0.0f, reportedDurationMs, 0.0f, 0.0f,
                    new byte[EsdxFormat.SPECTRUM_BINS],
                    new byte[EsdxFormat.HEAD_ENV_BYTES],
                    new byte[EsdxFormat.FULL_ENV_POINTS],
                    0.0f, -96.0f, 0.0f, 0.0f, 0.0f
            );
        }

        // 1. Sample-level peak index and 10%->90% attack time
        int peakSampleIdx = 0;
        float samplePeak = 0.0f;
        for (int i = 0; i < n; i++) {
            float abs = Math.abs(samples[i]);
            if (abs > samplePeak) {
                samplePeak = abs;
                peakSampleIdx = i;
            }
        }
        int rise10 = peakSampleIdx;
        int rise90 = peakSampleIdx;
        if (samplePeak > 1e-6f) {
            float t10 = samplePeak * 0.1f;
            float t90 = samplePeak * 0.9f;
            for (int i = 0; i <= peakSampleIdx; i++) {
                if (Math.abs(samples[i]) >= t10) {
                    rise10 = i;
                    break;
                }
            }
            for (int i = rise10; i <= peakSampleIdx; i++) {
                if (Math.abs(samples[i]) >= t90) {
                    rise90 = i;
                    break;
                }
            }
        }
        float attackMs = Math.max(0.5f, (float) (((rise90 - rise10) * 1000.0d) / ANALYSIS_RATE));

        // 2. 10 ms hop RMS curve for T20 decay and active-frame selection
        int hopCount = Math.max(1, (n + HOP_SAMPLES - 1) / HOP_SAMPLES);
        double[] hopRms = new double[hopCount];
        double maxHopRms = 0.0d;
        int maxHopIdx = 0;
        for (int h = 0; h < hopCount; h++) {
            int s = h * HOP_SAMPLES;
            int e = Math.min(n, s + HOP_SAMPLES);
            double sumSq = 0.0d;
            for (int i = s; i < e; i++) {
                double v = samples[i];
                sumSq += v * v;
            }
            double rms = Math.sqrt(sumSq / Math.max(1, e - s));
            hopRms[h] = rms;
            if (rms > maxHopRms) {
                maxHopRms = rms;
                maxHopIdx = h;
            }
        }

        double maxHopDb = 20.0d * Math.log10(Math.max(EPS, maxHopRms));
        double t20ThreshDb = maxHopDb - 20.0d;
        double t20Hops = Math.max(1, hopCount - maxHopIdx);
        for (int h = maxHopIdx + 1; h < hopCount; h++) {
            double db = 20.0d * Math.log10(Math.max(EPS, hopRms[h]));
            if (db <= t20ThreshDb) {
                double prevDb = 20.0d * Math.log10(Math.max(EPS, hopRms[h - 1]));
                double frac = (prevDb > db) ? (prevDb - t20ThreshDb) / (prevDb - db) : 0.0d;
                t20Hops = (h - 1 - maxHopIdx) + Math.max(0.0d, Math.min(1.0d, frac));
                break;
            }
        }
        float t20Ms = (float) Math.max(5.0d, t20Hops * 10.0d);

        // 3. 32-point full RMS envelope (peak-normalized dB)
        byte[] fullEnv32 = new byte[EsdxFormat.FULL_ENV_POINTS];
        double[] fullPointRms = new double[EsdxFormat.FULL_ENV_POINTS];
        double fullMaxRms = EPS;
        for (int p = 0; p < EsdxFormat.FULL_ENV_POINTS; p++) {
            int s = (int) (((long) p * n) / EsdxFormat.FULL_ENV_POINTS);
            int e = (int) (((long) (p + 1) * n) / EsdxFormat.FULL_ENV_POINTS);
            if (e <= s) {
                e = Math.min(n, s + 1);
            }
            double sumSq = 0.0d;
            for (int i = s; i < e; i++) {
                double v = samples[i];
                sumSq += v * v;
            }
            double rms = Math.sqrt(sumSq / Math.max(1, e - s));
            fullPointRms[p] = rms;
            if (rms > fullMaxRms) {
                fullMaxRms = rms;
            }
        }
        for (int p = 0; p < EsdxFormat.FULL_ENV_POINTS; p++) {
            double relDb = 20.0d * Math.log10(Math.max(EPS, fullPointRms[p] / fullMaxRms));
            fullEnv32[p] = EsdxFormat.quantizeDb(relDb);
        }

        // 4. STFT analysis (2048-point Hann, 10 ms hop) for averaged spectrum, centroid, f0, HNR, and 8x32 head env
        double[] real = new double[FFT_SIZE];
        double[] imag = new double[FFT_SIZE];
        int halfBins = FFT_SIZE / 2 + 1;
        double[] avgPower = new double[halfBins];
        double[][] headRaw = new double[EsdxFormat.HEAD_FRAMES][EsdxFormat.HEAD_BANDS];
        double headPeakPower = EPS;
        double binHz = (double) ANALYSIS_RATE / FFT_SIZE;

        // Precompute 8-band bin boundaries spanning 20 Hz..12,000 Hz
        int[] headBandStart = new int[EsdxFormat.HEAD_BANDS];
        int[] headBandEnd = new int[EsdxFormat.HEAD_BANDS];
        for (int b = 0; b < EsdxFormat.HEAD_BANDS; b++) {
            double fLo = 20.0d * Math.pow(600.0d, (double) b / EsdxFormat.HEAD_BANDS);
            double fHi = 20.0d * Math.pow(600.0d, (double) (b + 1) / EsdxFormat.HEAD_BANDS);
            headBandStart[b] = Math.max(1, (int) Math.floor(fLo / binHz));
            headBandEnd[b] = Math.min(halfBins - 1, Math.max(headBandStart[b], (int) Math.ceil(fHi / binHz)));
        }

        int activeSpecFrames = 0;
        double activeFloor = maxHopRms * 0.0316d; // -30 dB below peak hop
        int maxHopsToScan = Math.min(hopCount, 128);
        for (int h = 0; h < maxHopsToScan; h++) {
            int center = h * HOP_SAMPLES + (HOP_SAMPLES / 2);
            int half = FFT_SIZE / 2;
            int start = center - half;
            for (int i = 0; i < FFT_SIZE; i++) {
                int idx = start + i;
                real[i] = (idx >= 0 && idx < n) ? samples[idx] * HANN[i] : 0.0d;
                imag[i] = 0.0d;
            }
            FastFourierTransform.fft(real, imag);

            boolean active = hopRms[h] >= activeFloor || h == maxHopIdx;
            if (active) {
                activeSpecFrames++;
            }
            for (int k = 1; k < halfBins; k++) {
                double pwr = real[k] * real[k] + imag[k] * imag[k];
                if (active) {
                    avgPower[k] += pwr;
                }
            }
            if (h < EsdxFormat.HEAD_FRAMES) {
                for (int b = 0; b < EsdxFormat.HEAD_BANDS; b++) {
                    double bandSum = 0.0d;
                    for (int k = headBandStart[b]; k <= headBandEnd[b]; k++) {
                        bandSum += real[k] * real[k] + imag[k] * imag[k];
                    }
                    headRaw[h][b] = bandSum;
                    if (bandSum > headPeakPower) {
                        headPeakPower = bandSum;
                    }
                }
            }
        }
        if (activeSpecFrames > 0) {
            for (int k = 1; k < halfBins; k++) {
                avgPower[k] /= activeSpecFrames;
            }
        }

        byte[] headEnv256 = new byte[EsdxFormat.HEAD_ENV_BYTES];
        for (int h = 0; h < EsdxFormat.HEAD_FRAMES; h++) {
            int rowOff = h * EsdxFormat.HEAD_BANDS;
            for (int b = 0; b < EsdxFormat.HEAD_BANDS; b++) {
                double relDb = h < hopCount
                        ? 10.0d * Math.log10(Math.max(EPS, headRaw[h][b] / headPeakPower))
                        : EsdxFormat.MIN_DB;
                headEnv256[rowOff + b] = EsdxFormat.quantizeDb(relDb);
            }
        }

        // 5. 64-bin 1/6-octave log-frequency spectrum (20 Hz .. 20 kHz+)
        double[] specPower = new double[EsdxFormat.SPECTRUM_BINS];
        double maxSpecPower = EPS;
        double halfStep = Math.pow(2.0d, 1.0d / (2.0d * EsdxFormat.SPECTRUM_BINS_PER_OCTAVE));
        for (int b = 0; b < EsdxFormat.SPECTRUM_BINS; b++) {
            double fc = EsdxFormat.spectrumBinFreqHz(b);
            double fLo = fc / halfStep;
            double fHi = fc * halfStep;
            double sum = 0.0d;
            if (fHi <= ANALYSIS_RATE * 0.5d) {
                int kLo = (int) Math.floor(fLo / binHz);
                int kHi = (int) Math.ceil(fHi / binHz);
                if (kHi <= kLo + 1) {
                    // Sub-bin interpolation for low frequencies
                    double exact = fc / binHz;
                    int idx = Math.max(1, Math.min(halfBins - 2, (int) Math.floor(exact)));
                    double frac = Math.max(0.0d, Math.min(1.0d, exact - idx));
                    sum = avgPower[idx] * (1.0d - frac) + avgPower[idx + 1] * frac;
                } else {
                    int lo = Math.max(1, kLo);
                    int hi = Math.min(halfBins - 1, kHi);
                    for (int k = lo; k <= hi; k++) {
                        sum += avgPower[k];
                    }
                }
            }
            specPower[b] = sum;
            if (sum > maxSpecPower) {
                maxSpecPower = sum;
            }
        }

        double[] specRelDb = new double[EsdxFormat.SPECTRUM_BINS];
        byte[] spectrum64 = new byte[EsdxFormat.SPECTRUM_BINS];
        for (int b = 0; b < EsdxFormat.SPECTRUM_BINS; b++) {
            double relDb = 10.0d * Math.log10(Math.max(EPS, specPower[b] / maxSpecPower));
            specRelDb[b] = relDb;
            spectrum64[b] = EsdxFormat.quantizeDb(relDb);
        }

        // 6. Centroid, Flatness, F0 & HNR
        double logFreqWeightSum = 0.0d;
        double totalPower = 0.0d;
        double flatLogSum = 0.0d;
        double flatArithSum = 0.0d;
        int flatCount = 0;
        for (int k = 1; k < halfBins; k++) {
            double f = k * binHz;
            double pwr = avgPower[k];
            if (f >= 20.0d && f <= 11_500.0d) {
                totalPower += pwr;
                logFreqWeightSum += pwr * Math.log(f);
                flatLogSum += Math.log(Math.max(pwr, 1e-18d));
                flatArithSum += pwr;
                flatCount++;
            }
        }
        double centroidHz = totalPower > EPS
                ? Math.exp(logFreqWeightSum / totalPower)
                : 440.0d;
        float logCentroid = (float) (Math.log(Math.max(20.0d, centroidHz)) / Math.log(2.0d));
        float flatness = 0.0f;
        if (flatCount > 0 && flatArithSum > 1e-15d) {
            double geom = Math.exp(flatLogSum / flatCount);
            double arith = flatArithSum / flatCount;
            flatness = (float) Math.max(0.0d, Math.min(1.0d, geom / Math.max(1e-18d, arith)));
        }

        // Harmonic salience for F0 and HNR across [44 Hz .. 4000 Hz]
        double[] avgMag = new double[halfBins];
        double totalMag = 0.0d;
        for (int k = 1; k < halfBins; k++) {
            avgMag[k] = Math.sqrt(avgPower[k]);
            totalMag += avgMag[k];
        }
        double bestF0 = centroidHz;
        double bestSalience = 0.0d;
        double bestHarmonicEnergy = 0.0d;
        int minF0Bin = Math.max(2, (int) Math.floor(44.0d / binHz));
        int maxF0Bin = Math.min(halfBins - 2, (int) Math.ceil(4000.0d / binHz));
        for (int k = minF0Bin; k <= maxF0Bin; k++) {
            if (avgMag[k] < avgMag[k - 1] || avgMag[k] < avgMag[k + 1]) {
                continue;
            }
            double f0 = parabolicFreq(avgMag, k, binHz);
            double sal = 0.0d;
            double harmPwr = 0.0d;
            for (int h = 1; h <= 6; h++) {
                double hf = f0 * h;
                if (hf >= ANALYSIS_RATE * 0.48d) {
                    break;
                }
                int hk = Math.min(halfBins - 2, Math.max(1, (int) Math.round(hf / binHz)));
                double lm = Math.max(avgMag[hk], Math.max(avgMag[hk - 1], avgMag[hk + 1]));
                sal += lm / Math.pow(h, 0.8d);
                harmPwr += lm * lm;
            }
            if (sal > bestSalience) {
                bestSalience = sal;
                bestF0 = f0;
                bestHarmonicEnergy = harmPwr;
            }
        }
        double totalSpecPwr = Math.max(EPS, flatArithSum);
        float f0Confidence = (float) Math.max(0.0d, Math.min(1.0d,
                (bestHarmonicEnergy / totalSpecPwr) * (1.0d - flatness * 0.7d)));
        float hnr = (float) Math.max(0.0d, Math.min(1.0d, bestHarmonicEnergy / totalSpecPwr));
        if (totalMag <= EPS) {
            bestF0 = 0.0d;
            f0Confidence = 0.0f;
            hnr = 0.0f;
        }
        float logF0 = bestF0 > 0.0d ? (float) (Math.log(bestF0) / Math.log(2.0d)) : 0.0f;

        // 7. 32-byte quantized pitch-invariant descriptor vector
        byte[] pitchInvariant = new byte[EsdxFormat.PITCH_INVARIANT_BYTES];
        pitchInvariant[0] = EsdxFormat.quantizeUnit(flatness);
        pitchInvariant[1] = EsdxFormat.quantizeUnit(hnr);
        pitchInvariant[2] = EsdxFormat.quantizeUnit(Math.log1p(attackMs * centroidHz / 1000.0d) / 8.0d);
        pitchInvariant[3] = EsdxFormat.quantizeUnit(Math.log1p(t20Ms * centroidHz / 1000.0d) / 10.0d);
        pitchInvariant[4] = EsdxFormat.quantizeUnit(
                Math.log1p((reportedDurationMs / 1000.0d) * Math.max(44.0d, bestF0)) / 10.0d);
        pitchInvariant[5] = EsdxFormat.quantizeUnit(f0Confidence);

        int shapeBins = EsdxFormat.PITCH_INVARIANT_BYTES - 6; // 26
        double[] shape = new double[shapeBins];
        double shapeMean = 0.0d;
        double minSpecLog2 = Math.log(EsdxFormat.MIN_SPECTRUM_HZ) / Math.log(2.0d);
        for (int i = 0; i < shapeBins; i++) {
            double relOct = -3.0d + (6.0d * i) / (shapeBins - 1);
            double targetLog2Hz = logCentroid + relOct;
            double binPos = (targetLog2Hz - minSpecLog2) * EsdxFormat.SPECTRUM_BINS_PER_OCTAVE;
            double dbVal;
            if (binPos <= 0.0d) {
                dbVal = specRelDb[0];
            } else if (binPos >= EsdxFormat.SPECTRUM_BINS - 1) {
                dbVal = specRelDb[EsdxFormat.SPECTRUM_BINS - 1];
            } else {
                int lo = (int) Math.floor(binPos);
                double frac = binPos - lo;
                dbVal = specRelDb[lo] * (1.0d - frac) + specRelDb[lo + 1] * frac;
            }
            shape[i] = dbVal;
            shapeMean += dbVal;
        }
        shapeMean /= shapeBins;
        for (int i = 0; i < shapeBins; i++) {
            double centered = Math.max(-1.0d, Math.min(1.0d, (shape[i] - shapeMean) / 48.0d));
            pitchInvariant[6 + i] = EsdxFormat.quantizeUnit((centered + 1.0d) * 0.5d);
        }

        return new ExtractedDescriptor(
                pitchInvariant,
                logCentroid,
                logF0,
                reportedDurationMs,
                attackMs,
                t20Ms,
                spectrum64,
                headEnv256,
                fullEnv32,
                reportedPeak,
                reportedRmsDb,
                f0Confidence,
                flatness,
                hnr
        );
    }

    private static double parabolicFreq(double[] mag, int k, double binHz) {
        if (k <= 0 || k + 1 >= mag.length) {
            return k * binHz;
        }
        double alpha = Math.log(Math.max(mag[k - 1], EPS));
        double beta = Math.log(Math.max(mag[k], EPS));
        double gamma = Math.log(Math.max(mag[k + 1], EPS));
        double denom = alpha - 2.0d * beta + gamma;
        double delta = Math.abs(denom) > 1e-12d ? 0.5d * (alpha - gamma) / denom : 0.0d;
        delta = Math.max(-0.5d, Math.min(0.5d, delta));
        return (k + delta) * binHz;
    }
}
