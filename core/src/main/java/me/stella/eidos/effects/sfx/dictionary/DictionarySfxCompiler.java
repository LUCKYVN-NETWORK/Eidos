package me.stella.eidos.effects.sfx.dictionary;

import me.stella.eidos.effects.sfx.SfxConfig;
import me.stella.eidos.effects.sfx.SfxId;
import me.stella.eidos.effects.sfx.codec.ClientDecodedWave;
import me.stella.eidos.effects.sfx.codec.PcmAudio;
import me.stella.eidos.effects.sfx.codec.PcmNormalizer;
import me.stella.eidos.effects.sfx.dsp.CompiledSfx;
import me.stella.eidos.effects.sfx.dsp.FastFourierTransform;
import me.stella.eidos.effects.sfx.dsp.FourierSfxCompiler;
import me.stella.eidos.effects.sfx.dsp.SfxInstrumentPalette;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.CancellationException;
import java.util.function.BooleanSupplier;

/**
 * Engine-only dictionary-backed SFX compiler performing 3-pass acoustic matching and decay-aware
 * power-domain non-negative orthogonal matching pursuit (NN-OMP) over an {@link EsdxIndex} and optional
 * {@link WaveBankStore}.
 * <p>
 * Falls back transparently to {@link FourierSfxCompiler} when no dictionary is available, and fails soft to
 * descriptor-domain synthesis whenever individual wave recordings are absent from the local bank.
 */
@ApiStatus.Internal
public final class DictionarySfxCompiler {

    private static final int ANALYSIS_RATE = ClientSoundMirror.DEFAULT_ANALYSIS_SAMPLE_RATE; // 24,000 Hz
    private static final int HOP_SAMPLES = 240; // 10 ms
    private static final int HOPS_PER_TICK = 5;  // 50 ms
    private static final int TICK_SAMPLES = HOP_SAMPLES * HOPS_PER_TICK; // 1200
    private static final int FFT_SIZE = 2048;
    private static final double[] HANN = FastFourierTransform.hannWindow(FFT_SIZE);

    private static final int PASS1_TOP_K = 64;
    private static final int PASS2_TOP_K = 18;
    private static final double TAIL_PENALTY_LAMBDA = 6.0d;
    private static final double SHORT_REM_TAIL_PENALTY_LAMBDA = 10.0d;
    private static final double LINEAR_TAIL_PENALTY_LAMBDA = 0.55d;
    private static final double SHORT_REM_LINEAR_TAIL_PENALTY_LAMBDA = 0.90d;
    private static final double OVERSHOOT_PENALTY_LAMBDA = 0.65d;
    private static final double MIN_OMP_COSINE = 0.28d;
    private static final double MIN_TICK0_COSINE = 0.22d;
    private static final double STFT_PARSEVAL_POWER_FACTOR = 0.75d;
    private static final double[] PRIMARY_PITCH_OFFSETS = {0.0d, -0.5d, 0.5d, -1.0d, 1.0d, -2.0d, 2.0d};
    private static final double[] SECONDARY_PITCH_OFFSETS = {0.0d, -0.5d, 0.5d, -1.0d, 1.0d};
    private static final double EPS = 1e-12d;

    private static final int[] BAND_LO_BIN;
    private static final int[] BAND_HI_BIN;
    private static final double[] BAND_EXACT_BIN;
    private static final double[] BAND_BIN_OVERCOUNT;

    static {
        int halfBins = FFT_SIZE / 2 + 1;
        double binHz = (double) ANALYSIS_RATE / FFT_SIZE;
        double halfStep = Math.pow(2.0d, 1.0d / (2.0d * EsdxFormat.SPECTRUM_BINS_PER_OCTAVE));
        BAND_LO_BIN = new int[EsdxFormat.SPECTRUM_BINS];
        BAND_HI_BIN = new int[EsdxFormat.SPECTRUM_BINS];
        BAND_EXACT_BIN = new double[EsdxFormat.SPECTRUM_BINS];
        BAND_BIN_OVERCOUNT = new double[EsdxFormat.SPECTRUM_BINS];
        double[] fftBinMultiplicity = new double[halfBins];
        for (int b = 0; b < EsdxFormat.SPECTRUM_BINS; b++) {
            double fc = EsdxFormat.spectrumBinFreqHz(b);
            double fLo = fc / halfStep;
            double fHi = fc * halfStep;
            BAND_EXACT_BIN[b] = fc / binHz;
            if (fHi <= ANALYSIS_RATE * 0.5d) {
                int kLo = (int) Math.floor(fLo / binHz);
                int kHi = (int) Math.ceil(fHi / binHz);
                BAND_LO_BIN[b] = Math.max(1, Math.min(halfBins - 1, kLo));
                BAND_HI_BIN[b] = Math.max(BAND_LO_BIN[b], Math.min(halfBins - 1, kHi));
                if (BAND_HI_BIN[b] <= BAND_LO_BIN[b] + 1) {
                    int idx = Math.max(1, Math.min(halfBins - 2, (int) Math.floor(BAND_EXACT_BIN[b])));
                    double frac = Math.max(0.0d, Math.min(1.0d, BAND_EXACT_BIN[b] - idx));
                    fftBinMultiplicity[idx] += (1.0d - frac);
                    fftBinMultiplicity[idx + 1] += frac;
                } else {
                    for (int k = BAND_LO_BIN[b]; k <= BAND_HI_BIN[b]; k++) {
                        fftBinMultiplicity[k] += 1.0d;
                    }
                }
            } else {
                BAND_LO_BIN[b] = -1;
                BAND_HI_BIN[b] = -1;
            }
        }
        for (int b = 0; b < EsdxFormat.SPECTRUM_BINS; b++) {
            int kLo = BAND_LO_BIN[b];
            if (kLo < 0) {
                BAND_BIN_OVERCOUNT[b] = 0.0d;
                continue;
            }
            int kHi = BAND_HI_BIN[b];
            if (kHi <= kLo + 1) {
                int idx = Math.max(1, Math.min(halfBins - 2, (int) Math.floor(BAND_EXACT_BIN[b])));
                double frac = Math.max(0.0d, Math.min(1.0d, BAND_EXACT_BIN[b] - idx));
                BAND_BIN_OVERCOUNT[b] = Math.max(1.0d,
                        fftBinMultiplicity[idx] * (1.0d - frac) + fftBinMultiplicity[idx + 1] * frac);
            } else {
                double sum = 0.0d;
                for (int k = kLo; k <= kHi; k++) {
                    sum += fftBinMultiplicity[k];
                }
                BAND_BIN_OVERCOUNT[b] = Math.max(1.0d, sum / (kHi - kLo + 1));
            }
        }
    }

    private DictionarySfxCompiler() {
    }

    /**
     * Result of re-voicing a dictionary voice to a transposed target frequency.
     */
    public record RevoicedHit(
            int leafId,
            String soundKey,
            float packetPitch,
            float leafPitchMultiplier,
            float leafVolumeMultiplier,
            int attenuationDistance,
            int sourceDurationMillis,
            long seed
    ) {
    }

    /**
     * Compiles {@code rawPcm} using {@code dictionary}, falling back to {@link FourierSfxCompiler} if the
     * dictionary cannot initialize.
     */
    public static CompiledSfx compile(SfxId id,
                                      PcmAudio rawPcm,
                                      String sourceSha256,
                                      SfxConfig config,
                                      @Nullable VanillaSoundDictionary dictionary,
                                      BooleanSupplier cancelled) {
        Objects.requireNonNull(id, "id cannot be null");
        Objects.requireNonNull(rawPcm, "rawPcm cannot be null");
        Objects.requireNonNull(sourceSha256, "sourceSha256 cannot be null");
        Objects.requireNonNull(config, "config cannot be null");
        checkCancelled(cancelled);

        if (dictionary == null || !config.dictionaryEnabled() || !dictionary.ensureInitialized()) {
            return FourierSfxCompiler.compile(
                    id, rawPcm, sourceSha256, config, SfxInstrumentPalette.vanillaHybrid(), cancelled);
        }
        EsdxIndex index = dictionary.index();
        if (index == null || index.waveCount() == 0) {
            return FourierSfxCompiler.compile(
                    id, rawPcm, sourceSha256, config, SfxInstrumentPalette.vanillaHybrid(), cancelled);
        }
        return compile(id, rawPcm, sourceSha256, config, index, dictionary.bankStore(), cancelled);
    }

    /**
     * Compiles {@code rawPcm} against an explicit {@link EsdxIndex} and optional {@link WaveBankStore}.
     */
    public static CompiledSfx compile(SfxId id,
                                      PcmAudio rawPcm,
                                      String sourceSha256,
                                      SfxConfig config,
                                      EsdxIndex index,
                                      @Nullable WaveBankStore bankStore,
                                      BooleanSupplier cancelled) {
        Objects.requireNonNull(id, "id cannot be null");
        Objects.requireNonNull(rawPcm, "rawPcm cannot be null");
        Objects.requireNonNull(sourceSha256, "sourceSha256 cannot be null");
        Objects.requireNonNull(config, "config cannot be null");
        Objects.requireNonNull(index, "index cannot be null");
        checkCancelled(cancelled);

        SfxInstrumentPalette fallbackPalette = SfxInstrumentPalette.vanillaHybrid();
        if (index.waveCount() == 0) {
            return FourierSfxCompiler.compile(id, rawPcm, sourceSha256, config, fallbackPalette, cancelled);
        }

        PcmAudio canonical = PcmNormalizer.toCanonical(rawPcm, cancelled);
        float[] samples = canonical.samples();
        long maxSamples = Math.max(1L, (ANALYSIS_RATE * config.maxDurationMillis()) / 1000L);
        if (samples.length > maxSamples) {
            samples = Arrays.copyOf(samples, (int) maxSamples);
        }
        long durationMillis = (samples.length * 1000L) / ANALYSIS_RATE;
        boolean bankComplete = bankStore != null && bankStore.isBankComplete();

        float peak = 0.0f;
        for (float s : samples) {
            float abs = Math.abs(s);
            if (abs > peak) {
                peak = abs;
            }
        }
        if (samples.length == 0 || peak < 1e-5f) {
            return CompiledSfx.empty(id, durationMillis, sourceSha256, config.compilationOptionsHash(),
                    fallbackPalette, index.sha256(), bankComplete);
        }

        int hopCount = Math.max(1, (samples.length + HOP_SAMPLES - 1) / HOP_SAMPLES);
        int tickCount = Math.max(1, (hopCount + HOPS_PER_TICK - 1) / HOPS_PER_TICK);

        // Compute clip active loudness reference (95th percentile 10 ms RMS)
        double[] activeDbs = new double[hopCount];
        int activeCount = 0;
        for (int h = 0; h < hopCount; h++) {
            int s = h * HOP_SAMPLES;
            int e = Math.min(samples.length, s + HOP_SAMPLES);
            double sumSq = 0.0d;
            for (int i = s; i < e; i++) {
                double v = samples[i];
                sumSq += v * v;
            }
            double rms = Math.sqrt(sumSq / Math.max(1, e - s));
            if (rms > 1e-4d) {
                activeDbs[activeCount++] = 20.0d * Math.log10(rms);
            }
        }
        if (activeCount == 0) {
            return CompiledSfx.empty(id, durationMillis, sourceSha256, config.compilationOptionsHash(),
                    fallbackPalette, index.sha256(), bankComplete);
        }
        Arrays.sort(activeDbs, 0, activeCount);
        double refDb = activeDbs[Math.min(activeCount - 1, (int) Math.floor(activeCount * 0.95d))];
        double floorDb = refDb + config.noiseFloorDb();

        float[] targetBandPower = computeTickBandPower(samples, tickCount);
        float[] residual = targetBandPower.clone();
        float[] tickEnergies = new float[tickCount];
        float maxTickEnergy = 0.0f;
        for (int t = 0; t < tickCount; t++) {
            float e = tickEnergy(targetBandPower, t);
            tickEnergies[t] = e;
            if (e > maxTickEnergy) {
                maxTickEnergy = e;
            }
        }
        if (!(maxTickEnergy > 0.0f)) {
            return CompiledSfx.empty(id, durationMillis, sourceSha256, config.compilationOptionsHash(),
                    fallbackPalette, index.sha256(), bankComplete);
        }
        float floorRatio = (float) Math.pow(10.0d, (floorDb - refDb) / 10.0d);
        float minActiveEnergy = maxTickEnergy * Math.max(1e-5f, floorRatio);

        // Precompute eligible leaf per wave (best leaf if no pitch preference, plus all eligible leaves per wave)
        int waveCount = index.waveCount();
        boolean[] waveEligible = new boolean[waveCount];
        boolean[] waveAllSubtitled = new boolean[waveCount];
        int eligibleWaveCount = 0;
        for (int w = 0; w < waveCount; w++) {
            if (index.waveDeniedGameplay(w) || index.waveIsStereo(w) || index.waveFrames(w) <= 0) {
                continue;
            }
            int lStart = index.waveLeafStart(w);
            int lEnd = index.waveLeafEnd(w);
            boolean anyLeaf = false;
            boolean anyUnsubtitled = false;
            for (int c = lStart; c < lEnd; c++) {
                int l = index.waveLeafAt(c);
                if (isLeafEligible(index, l)) {
                    anyLeaf = true;
                    if (!index.eventHasSubtitle(index.leafEventId(l))) {
                        anyUnsubtitled = true;
                    }
                }
            }
            if (anyLeaf) {
                waveEligible[w] = true;
                waveAllSubtitled[w] = !anyUnsubtitled;
                eligibleWaveCount++;
            }
        }
        if (eligibleWaveCount == 0) {
            return FourierSfxCompiler.compile(id, rawPcm, sourceSha256, config, fallbackPalette, cancelled);
        }

        int maxVoicesPerTick = Math.max(1, Math.min(config.maxVoicesPerViewerPerTick(),
                config.maxTonalVoicesPerTick() + config.maxPercussiveVoicesPerTick()));
        float subtitlePenalty = config.subtitlePenalty();

        int[] tickOffsets = new int[tickCount + 1];
        List<EmittedDictVoice> allVoices = new ArrayList<>();
        List<RecentEmission> recentEmissions = new ArrayList<>();

        // Pre-allocate scratch buffers for Pass 1 & Pass 2
        int[] top64Waves = new int[PASS1_TOP_K];
        double[] top64Dists = new double[PASS1_TOP_K];
        List<Pass2Candidate> pass2List = new ArrayList<>(PASS1_TOP_K * 6);
        List<OmpCandidate> ompCandidates = new ArrayList<>(PASS2_TOP_K);

        for (int t = 0; t < tickCount; t++) {
            checkCancelled(cancelled);
            tickOffsets[t] = allVoices.size();

            float resEnergy = tickEnergy(residual, t);
            float origEnergy = tickEnergies[t];
            float prevOrigEnergy = t > 0 ? tickEnergies[t - 1] : 0.0f;
            boolean isOnset = origEnergy > prevOrigEnergy * 1.45f && origEnergy > minActiveEnergy;
            long remainingMs = (long) (tickCount - t) * CompiledSfx.TICK_MILLIS;
            float minDeficitRatio = (t == 0 || isOnset) ? 0.24f : 0.28f;
            boolean residualDominant = resEnergy > minActiveEnergy
                    && (resEnergy >= origEnergy * minDeficitRatio || isOnset);
            if (!residualDominant) {
                continue;
            }

            // Build short target segment starting at tick t (~120 ms) so rapid arpeggios stay isolated
            int segStartSample = t * TICK_SAMPLES;
            int segEndSample = Math.min(samples.length, segStartSample + (int) (0.12d * ANALYSIS_RATE));
            float[] segSamples = Arrays.copyOfRange(samples, segStartSample, segEndSample);
            WaveDescriptorExtractor.ExtractedDescriptor segDesc = WaveDescriptorExtractor.extractFrom24k(segSamples);
            int headCompareFrames = Math.max(4, Math.min(EsdxFormat.HEAD_FRAMES, segSamples.length / HOP_SAMPLES));
            double[] targetSpecNorm = residualSpectrumNorm(residual, t);
            double[] peakLog2Hz = extractResidualPeakLog2Hz(segSamples, residual, targetBandPower, t, 4);

            // Late-clip guard: skip stationary sustain refreshes near clip end while a matching voice is still sounding
            if (t > 0 && !isOnset && remainingMs <= 150L) {
                double domLog2 = peakLog2Hz.length > 0 ? peakLog2Hz[0]
                        : (segDesc.f0Confidence() > 0.35f && segDesc.logF0() > 0.0f ? segDesc.logF0() : segDesc.logCentroid());
                boolean stationaryLate = false;
                for (int r = recentEmissions.size() - 1; r >= 0; r--) {
                    RecentEmission prev = recentEmissions.get(r);
                    if (prev.endTick > t && Math.abs(domLog2 - prev.centerLog2) < 0.13d) {
                        stationaryLate = true;
                        break;
                    }
                }
                if (stationaryLate) {
                    continue;
                }
            }

            boolean segLowFlatness = segDesc.flatness() < 0.14f;
            boolean segSteadyTonal = segLowFlatness && (segDesc.f0Confidence() > 0.30f || segDesc.hnr() > 0.30f);
            boolean segBroadbandNoise = segDesc.flatness() > 0.32f && segDesc.f0Confidence() < 0.28f;

            // Pass 1: Pitch-invariant KNN -> Top 64 waves
            int top64Count = 0;
            double worstTop64 = Double.POSITIVE_INFINITY;
            int worstIdx = 0;
            byte[] invArr = index.descPitchInvariantArray();
            byte[] segInv = segDesc.pitchInvariant32();

            boolean strictTonalFilter = false;
            if (segLowFlatness) {
                double segDomLog2 = peakLog2Hz.length > 0 ? peakLog2Hz[0]
                        : (segDesc.f0Confidence() > 0.35f && segDesc.logF0() > 0.0f ? segDesc.logF0() : segDesc.logCentroid());
                for (int w = 0; w < waveCount; w++) {
                    if (!waveEligible[w]) {
                        continue;
                    }
                    float wFlat = EsdxFormat.dequantizeUnit(invArr[index.pitchInvariantOffset(w)]);
                    float wF0Conf = EsdxFormat.dequantizeUnit(invArr[index.pitchInvariantOffset(w) + 5]);
                    if (wFlat <= 0.14f && wF0Conf >= 0.35f) {
                        double octaveDelta = segDomLog2 - waveReferenceLog2(index, w);
                        if (octaveDelta >= -1.08d && octaveDelta <= 1.08d) {
                            strictTonalFilter = true;
                            break;
                        }
                    }
                }
            }

            for (int w = 0; w < waveCount; w++) {
                if (!waveEligible[w]) {
                    continue;
                }
                float wFlat = EsdxFormat.dequantizeUnit(invArr[index.pitchInvariantOffset(w)]);
                float wF0Conf = EsdxFormat.dequantizeUnit(invArr[index.pitchInvariantOffset(w) + 5]);
                if (segLowFlatness && (strictTonalFilter
                        ? (wFlat > 0.14f || (segSteadyTonal && wF0Conf < 0.35f))
                        : (wFlat > 0.19f))) {
                    continue;
                }
                if (segBroadbandNoise && wFlat < 0.15f && wF0Conf > 0.45f) {
                    continue;
                }
                double dist = pitchInvariantDistance(segInv, invArr, index.pitchInvariantOffset(w));
                if (waveAllSubtitled[w] && subtitlePenalty > 0.0f) {
                    dist += subtitlePenalty * 0.45d;
                }
                if (top64Count < PASS1_TOP_K) {
                    top64Waves[top64Count] = w;
                    top64Dists[top64Count] = dist;
                    if (top64Count == 0 || dist > worstTop64) {
                        worstTop64 = dist;
                        worstIdx = top64Count;
                    }
                    top64Count++;
                } else if (dist < worstTop64) {
                    top64Waves[worstIdx] = w;
                    top64Dists[worstIdx] = dist;
                    worstTop64 = top64Dists[0];
                    worstIdx = 0;
                    for (int k = 1; k < PASS1_TOP_K; k++) {
                        if (top64Dists[k] > worstTop64) {
                            worstTop64 = top64Dists[k];
                            worstIdx = k;
                        }
                    }
                }
            }

            // Pass 2: Multi-peak sub-semitone 1/6-octave pitch solve + head-envelope correlation -> Top K
            pass2List.clear();
            double remainingClipMs = Math.max(50.0d, remainingMs);
            double[] anchorShifts = new double[6];
            boolean[] anchorIsTonal = new boolean[6];
            int[] testedQuantized = new int[48];
            boolean segHasF0 = segDesc.f0Confidence() > 0.35f && segDesc.logF0() > 0.0f;
            for (int i = 0; i < top64Count; i++) {
                int w = top64Waves[i];
                float wF0Conf = EsdxFormat.dequantizeUnit(invArr[index.pitchInvariantOffset(w) + 5]);
                boolean waveTonal = wF0Conf >= 0.35f && index.descLogF0(w) > 0.0f;
                double waveRefLog2 = waveReferenceLog2(index, w);
                double baseSemi = 12.0d * (segDesc.logCentroid() - index.descLogCentroid(w));
                double f0Semi = (segHasF0 && waveTonal)
                        ? 12.0d * (segDesc.logF0() - waveRefLog2)
                        : baseSemi;

                int anchorCount = 0;
                if (segHasF0 && waveTonal) {
                    anchorShifts[anchorCount] = f0Semi;
                    anchorIsTonal[anchorCount] = true;
                    anchorCount++;
                }
                for (double pkLog2 : peakLog2Hz) {
                    double pkSemi = 12.0d * (pkLog2 - waveRefLog2);
                    boolean dup = false;
                    for (int a = 0; a < anchorCount; a++) {
                        if (Math.abs(anchorShifts[a] - pkSemi) < 0.35d) {
                            dup = true;
                            break;
                        }
                    }
                    if (!dup && anchorCount < anchorShifts.length) {
                        anchorShifts[anchorCount] = pkSemi;
                        anchorIsTonal[anchorCount] = waveTonal;
                        anchorCount++;
                    }
                }
                boolean baseDup = false;
                for (int a = 0; a < anchorCount; a++) {
                    if (Math.abs(anchorShifts[a] - baseSemi) < 1.0d) {
                        baseDup = true;
                        break;
                    }
                }
                if ((!baseDup || anchorCount == 0) && anchorCount < anchorShifts.length) {
                    anchorShifts[anchorCount] = baseSemi;
                    anchorIsTonal[anchorCount] = false;
                    anchorCount++;
                }
                if (!waveTonal && index.descLogF0(w) > 0.0f && anchorCount < anchorShifts.length) {
                    double targetBodyLog2 = segHasF0 ? segDesc.logF0()
                            : (peakLog2Hz.length > 0 ? peakLog2Hz[0] : -1.0d);
                    if (targetBodyLog2 > 0.0d) {
                        double bodyF0Semi = 12.0d * (targetBodyLog2 - index.descLogF0(w));
                        boolean f0Dup = false;
                        for (int a = 0; a < anchorCount; a++) {
                            if (Math.abs(anchorShifts[a] - bodyF0Semi) < 0.75d) {
                                f0Dup = true;
                                break;
                            }
                        }
                        if (!f0Dup) {
                            anchorShifts[anchorCount] = bodyF0Semi;
                            anchorIsTonal[anchorCount] = false;
                            anchorCount++;
                        }
                    }
                }

                int testedCount = 0;
                // Evaluate exact anchors (ds == 0) before detuned offsets so offsets never shadow exact anchors
                for (int pass = 0; pass < 2; pass++) {
                    boolean exactOnly = (pass == 0);
                    for (int a = 0; a < anchorCount; a++) {
                        double anchor = anchorShifts[a];
                        boolean tonalAnchor = wF0Conf >= 0.35f && anchorIsTonal[a];
                        double[] offsets = a == 0 ? PRIMARY_PITCH_OFFSETS : SECONDARY_PITCH_OFFSETS;
                        for (double ds : offsets) {
                            if (exactOnly != (ds == 0.0d)) {
                                continue;
                            }
                            double pDesired = Math.pow(2.0d, (anchor + ds) / 12.0d);
                            float effPitch = (float) Math.max(
                                    ClientSoundMirror.MIN_EFFECTIVE_PITCH,
                                    Math.min(ClientSoundMirror.MAX_EFFECTIVE_PITCH, pDesired));
                            int six = quantizeThirtySecondSemitone(effPitch);
                            float canonicalPitch = (float) Math.max(
                                    ClientSoundMirror.MIN_EFFECTIVE_PITCH,
                                    Math.min(ClientSoundMirror.MAX_EFFECTIVE_PITCH, Math.pow(2.0d, six / 384.0d)));
                            boolean seen = false;
                            for (int k = 0; k < testedCount; k++) {
                                if (testedQuantized[k] == six) {
                                    seen = true;
                                    break;
                                }
                            }
                            if (seen || testedCount >= testedQuantized.length) {
                                continue;
                            }
                            testedQuantized[testedCount++] = six;

                            int bestLeaf = pickBestLeafForPitch(index, w, canonicalPitch, subtitlePenalty);
                            if (bestLeaf < 0) {
                                continue;
                            }
                            double specSim = shiftedSpectrumCosine(index, w, canonicalPitch, targetSpecNorm);
                            double headCorr = headEnvelopeCorrelation(index, w, canonicalPitch, segDesc.headEnv256(), headCompareFrames);
                            double playedMs = ClientSoundMirror.playedDurationSeconds(
                                    index.waveFrames(w), index.waveSampleRate(w), canonicalPitch) * 1000.0d;
                            double durRatio = playedMs / remainingClipMs;
                            double durScore = durRatio <= 1.20d ? 1.0d : Math.max(0.05d, Math.pow(1.20d / durRatio, 1.5d));
                            boolean hasSub = index.eventHasSubtitle(index.leafEventId(bestLeaf));
                            double subMul = GameplaySignalFilter.subtitleScoreMultiplier(hasSub, subtitlePenalty);
                            double exactAnchorBonus = tonalAnchor
                                    ? Math.exp(-(ds * ds) / (0.35d * 0.35d))
                                    : (1.0d - 0.002d * Math.abs(ds));
                            double score = (0.58d * specSim + 0.24d * headCorr + 0.18d * durScore) * subMul * exactAnchorBonus;
                            boolean exactAnchor = ds == 0.0d && (!waveTonal || anchorIsTonal[a]);
                            pass2List.add(new Pass2Candidate(w, bestLeaf, canonicalPitch, six, score, exactAnchor));
                        }
                    }
                }
            }

            if (pass2List.isEmpty()) {
                continue;
            }
            pass2List.sort(Comparator.comparingDouble((Pass2Candidate c) -> c.score).reversed()
                    .thenComparingInt(c -> c.waveId)
                    .thenComparingInt(c -> c.pitchSixteenth)
                    .thenComparingInt(c -> c.leafId));

            // Fill ompCandidates keeping at most 1 candidate per wave pitch cluster while preserving exact tonal anchors
            ompCandidates.clear();
            for (int i = 0; i < pass2List.size(); i++) {
                Pass2Candidate c = pass2List.get(i);
                float cFlat = EsdxFormat.dequantizeUnit(invArr[index.pitchInvariantOffset(c.waveId)]);
                float cHnr = EsdxFormat.dequantizeUnit(invArr[index.pitchInvariantOffset(c.waveId) + 1]);
                float cF0Conf = EsdxFormat.dequantizeUnit(invArr[index.pitchInvariantOffset(c.waveId) + 5]);
                boolean cBroadband = cFlat >= 0.20f && (cF0Conf < 0.40f || cHnr < 0.30f);
                boolean cTonal = cF0Conf >= 0.35f;
                int minClusterDelta = cBroadband ? 64 : 80;
                int replaceIdx = -1;
                boolean clusteredDup = false;
                for (int eIdx = 0; eIdx < ompCandidates.size(); eIdx++) {
                    OmpCandidate existing = ompCandidates.get(eIdx);
                    if (existing.candidate.waveId == c.waveId) {
                        int clusterLimit = (cTonal && c.exactAnchor && existing.candidate.exactAnchor)
                                ? 48
                                : minClusterDelta;
                        if (Math.abs(existing.candidate.pitchSixteenth - c.pitchSixteenth) < clusterLimit) {
                            if (cTonal && c.exactAnchor && !existing.candidate.exactAnchor) {
                                replaceIdx = eIdx;
                            } else {
                                clusteredDup = true;
                            }
                            break;
                        }
                    }
                }
                if (clusteredDup) {
                    continue;
                }
                if (replaceIdx >= 0) {
                    WaveBankStore.PitchedAtom atom = obtainPitchedAtom(index, bankStore, c.waveId, c.effectivePitch,
                            c.pitchSixteenth, config.resampleMode(), cancelled);
                    if (atom != null && atom.totalEnergy() > 0.0f) {
                        ompCandidates.set(replaceIdx, new OmpCandidate(c, atom));
                    }
                    continue;
                }
                if (ompCandidates.size() >= PASS2_TOP_K) {
                    continue;
                }
                WaveBankStore.PitchedAtom atom = obtainPitchedAtom(index, bankStore, c.waveId, c.effectivePitch,
                        c.pitchSixteenth, config.resampleMode(), cancelled);
                if (atom != null && atom.totalEnergy() > 0.0f) {
                    ompCandidates.add(new OmpCandidate(c, atom));
                }
            }
            if (ompCandidates.isEmpty()) {
                continue;
            }

            // Pass 3: Decay-aware power-domain NN-OMP with local cosine horizon, gain-aware overshoot & tail veto
            boolean[] picked = new boolean[ompCandidates.size()];
            List<OmpCandidate> tickSelected = new ArrayList<>(maxVoicesPerTick);
            int emittedHere = 0;
            int remTicks = tickCount - t;
            int tickCap = (!isOnset && t > 0) ? Math.min(maxVoicesPerTick, 3) : maxVoicesPerTick;
            double tailLambda = (t > 0 && remainingMs <= 250L) ? SHORT_REM_TAIL_PENALTY_LAMBDA : TAIL_PENALTY_LAMBDA;
            double linearTailLambda = (t > 0 && remainingMs <= 250L)
                    ? SHORT_REM_LINEAR_TAIL_PENALTY_LAMBDA
                    : LINEAR_TAIL_PENALTY_LAMBDA;
            boolean strongOnset = origEnergy > prevOrigEnergy * 2.2f && origEnergy > minActiveEnergy;
            double emptyBandWeight = segSteadyTonal ? 3.2d : 2.2d;
            double[] tickPeakResBand = new double[remTicks];
            double[] localTickAtomEnergy = new double[4];
            double[] localTickDot = new double[4];
            double[] localTickAtomSq = new double[4];
            double[] localTickResSq = new double[4];

            while (emittedHere < tickCap) {
                float curResEnergy = tickEnergy(residual, t);
                if (curResEnergy <= Math.max(minActiveEnergy * 0.50f, origEnergy * 0.16f)) {
                    break;
                }
                for (int k = 0; k < remTicks; k++) {
                    int rOff = (t + k) * EsdxFormat.SPECTRUM_BINS;
                    double pk = 0.0d;
                    for (int b = 0; b < EsdxFormat.SPECTRUM_BINS; b++) {
                        double rv = residual[rOff + b];
                        if (rv > pk) {
                            pk = rv;
                        }
                    }
                    tickPeakResBand[k] = pk;
                }
                int bestIdx = -1;
                double bestObjective = 0.0d;
                double bestAlpha = 0.0d;

                for (int i = 0; i < ompCandidates.size(); i++) {
                    if (picked[i]) {
                        continue;
                    }
                    OmpCandidate cand = ompCandidates.get(i);
                    int candWave = cand.candidate.waveId;
                    double candSemi = cand.candidate.pitchSixteenth / 32.0d;
                    double candCenterLog2 = effectiveCenterLog2(index, candWave, cand.candidate.effectivePitch);
                    float candFlat = EsdxFormat.dequantizeUnit(invArr[index.pitchInvariantOffset(candWave)]);
                    float candHnr = EsdxFormat.dequantizeUnit(invArr[index.pitchInvariantOffset(candWave) + 1]);
                    float candF0Conf = EsdxFormat.dequantizeUnit(invArr[index.pitchInvariantOffset(candWave) + 5]);
                    if (segLowFlatness && (strictTonalFilter
                            ? (candFlat > 0.14f || (segSteadyTonal && candF0Conf < 0.35f))
                            : (candFlat > 0.19f))) {
                        continue;
                    }
                    if (segBroadbandNoise && candFlat < 0.15f && candF0Conf > 0.45f) {
                        continue;
                    }

                    WaveBankStore.PitchedAtom atom = cand.atom;
                    float[] aPow = atom.bandPowerTicks();
                    int aTicks = atom.tickCount();
                    int overlap = Math.min(aTicks, remTicks);

                    double dotActive = 0.0d;
                    double normActive = 0.0d;
                    double resOverlapNorm = 0.0d;
                    double resOverlapEnergySum = 0.0d;
                    double tick0Dot = 0.0d;
                    double tick0AtomSq = 0.0d;
                    double tick0ResSq = 0.0d;
                    double atomPeakTickEnergy = 0.0d;
                    int localCap = Math.min(overlap, 4);

                    for (int k = 0; k < overlap; k++) {
                        int rOff = (t + k) * EsdxFormat.SPECTRUM_BINS;
                        int aOff = k * EsdxFormat.SPECTRUM_BINS;
                        double kDot = 0.0d;
                        double kAtomSq = 0.0d;
                        double kResSq = 0.0d;
                        double kAtomEnergy = 0.0d;
                        for (int b = 0; b < EsdxFormat.SPECTRUM_BINS; b++) {
                            double rVal = residual[rOff + b];
                            double aVal = aPow[aOff + b];
                            kDot += rVal * aVal;
                            kAtomSq += aVal * aVal;
                            kResSq += rVal * rVal;
                            kAtomEnergy += aVal;
                            resOverlapEnergySum += rVal;
                        }
                        dotActive += kDot;
                        normActive += kAtomSq;
                        resOverlapNorm += kResSq;
                        if (kAtomEnergy > atomPeakTickEnergy) {
                            atomPeakTickEnergy = kAtomEnergy;
                        }
                        if (k == 0) {
                            tick0Dot = kDot;
                            tick0AtomSq = kAtomSq;
                            tick0ResSq = kResSq;
                        }
                        if (k < localCap) {
                            localTickAtomEnergy[k] = kAtomEnergy;
                            localTickDot[k] = kDot;
                            localTickAtomSq[k] = kAtomSq;
                            localTickResSq[k] = kResSq;
                        }
                    }
                    if (dotActive <= 0.0d || normActive <= EPS || resOverlapNorm <= EPS) {
                        continue;
                    }
                    double overlapCosine = dotActive / Math.sqrt(resOverlapNorm * normActive);
                    double tick0Cosine = (tick0AtomSq > EPS && tick0ResSq > EPS)
                            ? tick0Dot / Math.sqrt(tick0ResSq * tick0AtomSq)
                            : 0.0d;

                    // Local cosine horizon over atom's effective support (<= 3 ticks, or ticks >= 6.25% peak capped at 4)
                    double localDot = 0.0d;
                    double localAtomSq = 0.0d;
                    double localResSq = 0.0d;
                    int localSupportEnd = Math.min(overlap, 3);
                    double supportThresh = 0.0625d * atomPeakTickEnergy;
                    for (int k = 0; k < localCap; k++) {
                        boolean inLocal = (k == 0)
                                || (k < localSupportEnd && localTickAtomEnergy[k] >= supportThresh);
                        if (inLocal) {
                            localDot += localTickDot[k];
                            localAtomSq += localTickAtomSq[k];
                            localResSq += localTickResSq[k];
                        }
                    }
                    double localOverlapCosine = (localAtomSq > EPS && localResSq > EPS)
                            ? localDot / Math.sqrt(localResSq * localAtomSq)
                            : 0.0d;
                    double effectiveCosine = Math.max(overlapCosine, localOverlapCosine);
                    if (effectiveCosine < MIN_OMP_COSINE || tick0Cosine < MIN_TICK0_COSINE) {
                        continue;
                    }

                    // Same-tick clustering guard: allow polyphonic tonal chords >= 1.8 st apart; disallow same broadband wave twice on one tick
                    boolean candBroadband = candFlat >= 0.20f && (candF0Conf < 0.40f || candHnr < 0.30f);
                    boolean candPercussiveOrBroadband = candFlat >= 0.15f || candF0Conf < 0.40f;
                    double sameWaveMinDelta = candPercussiveOrBroadband ? 6.0d : 1.8d;
                    boolean sameTickConflict = false;
                    for (OmpCandidate sel : tickSelected) {
                        if (sel.candidate.waveId == candWave
                                && (candBroadband || Math.abs((sel.candidate.pitchSixteenth / 32.0d) - candSemi) < sameWaveMinDelta)) {
                            sameTickConflict = true;
                            break;
                        }
                        double selCenterLog2 = effectiveCenterLog2(index, sel.candidate.waveId, sel.candidate.effectivePitch);
                        if (Math.abs(candCenterLog2 - selCenterLog2) < 0.10d && effectiveCosine < 0.45d) {
                            sameTickConflict = true;
                            break;
                        }
                    }
                    if (sameTickConflict) {
                        continue;
                    }

                    // Anti-buzz retrigger gate: pitch-independent for percussive/broadband (100 ms broadband, 150 ms percussive/tonal)
                    int cooldownTicks = candBroadband ? 2 : 3;
                    boolean recentBuzz = false;
                    for (int r = recentEmissions.size() - 1; r >= 0; r--) {
                        RecentEmission prev = recentEmissions.get(r);
                        int dt = t - prev.tick;
                        if (dt == 0) {
                            continue;
                        }
                        if (dt >= 4) {
                            break;
                        }
                        boolean closePitch = Math.abs(candCenterLog2 - prev.centerLog2) < 0.13d;
                        boolean sameWaveCluster = prev.waveId == candWave
                                && (candPercussiveOrBroadband || Math.abs(candSemi - prev.pitchSemi) < 2.5d);
                        boolean allowOnsetBypass = candPercussiveOrBroadband ? strongOnset : isOnset;
                        if (!allowOnsetBypass && dt < cooldownTicks && (sameWaveCluster || (!candBroadband && closePitch))) {
                            recentBuzz = true;
                            break;
                        }
                    }
                    if (recentBuzz) {
                        continue;
                    }

                    double postTailNorm = 0.0d;
                    double postTailEnergySum = 0.0d;
                    int postTailTicks = Math.max(0, aTicks - overlap);
                    for (int k = overlap; k < aTicks; k++) {
                        int aOff = k * EsdxFormat.SPECTRUM_BINS;
                        for (int b = 0; b < EsdxFormat.SPECTRUM_BINS; b++) {
                            double aVal = aPow[aOff + b];
                            postTailNorm += aVal * aVal;
                            postTailEnergySum += aVal;
                        }
                    }

                    double alpha = Math.min(1.0d, dotActive / Math.max(EPS, normActive + 0.50d * postTailNorm));
                    double gain = Math.sqrt(alpha);
                    if (gain < 0.04d) {
                        continue;
                    }

                    double alphaOvershootSq = 0.0d;
                    double tick0EmptyExcess = 0.0d;
                    for (int k = 0; k < overlap; k++) {
                        int rOff = (t + k) * EsdxFormat.SPECTRUM_BINS;
                        int aOff = k * EsdxFormat.SPECTRUM_BINS;
                        double emptyThresh = 0.02d * tickPeakResBand[k];
                        double tickEmptyExcess = 0.0d;
                        for (int b = 0; b < EsdxFormat.SPECTRUM_BINS; b++) {
                            double rVal = residual[rOff + b];
                            double over = alpha * aPow[aOff + b] - rVal;
                            if (over > 0.0d) {
                                if (rVal < emptyThresh) {
                                    alphaOvershootSq += emptyBandWeight * over * over;
                                    tickEmptyExcess += over;
                                } else {
                                    alphaOvershootSq += over * over;
                                }
                            }
                        }
                        if (tickEmptyExcess > 0.0d) {
                            alphaOvershootSq += emptyBandWeight * tickEmptyExcess * tickEmptyExcess;
                            if (k == 0) {
                                tick0EmptyExcess = tickEmptyExcess;
                            }
                        }
                    }

                    double linearTailExposure = postTailTicks > 0
                            ? (alpha * postTailEnergySum * (1.0d + 0.15d * postTailTicks)) / Math.max(EPS, resOverlapEnergySum)
                            : 0.0d;
                    double tailPenaltyTerm = tailLambda * (alpha * alpha * postTailNorm)
                            + linearTailLambda * linearTailExposure * resOverlapNorm;

                    double baseReduction = 2.0d * alpha * dotActive - alpha * alpha * normActive;
                    // Evaluate timbral/harmonic pollution at tick 0 so frequency sweeps aren't penalized for later-tick overhang
                    double tick0EmptyPollution = tick0EmptyExcess / Math.max(EPS, alpha * localTickAtomEnergy[0]);
                    boolean cleanTonalTarget = segSteadyTonal || segLowFlatness;
                    double emptyExcessRatio = Math.max(0.0d, tick0EmptyPollution - (cleanTonalTarget ? 0.05d : 0.12d));
                    double pollutionWeight = cleanTonalTarget
                            ? ((allVoices.isEmpty() && emittedHere == 0) ? 6.0d : 11.5d)
                            : 2.8d;
                    double emptyPollutionPenalty = baseReduction > 0.0d
                            ? baseReduction * emptyExcessRatio * pollutionWeight
                            : 0.0d;

                    double netGain = baseReduction
                            - OVERSHOOT_PENALTY_LAMBDA * alphaOvershootSq
                            - emptyPollutionPenalty
                            - tailPenaltyTerm;
                    double minNetGain = 0.04d * Math.max(tick0ResSq, resOverlapNorm * 0.25d);
                    if (netGain <= minNetGain) {
                        continue;
                    }

                    boolean hasSub = index.eventHasSubtitle(index.leafEventId(cand.candidate.leafId));
                    double obj = netGain * GameplaySignalFilter.subtitleScoreMultiplier(hasSub, subtitlePenalty);
                    if (obj > bestObjective) {
                        bestObjective = obj;
                        bestIdx = i;
                        bestAlpha = alpha;
                    }
                }

                if (bestIdx < 0) {
                    break;
                }
                picked[bestIdx] = true;
                OmpCandidate chosen = ompCandidates.get(bestIdx);
                tickSelected.add(chosen);
                WaveBankStore.PitchedAtom atom = chosen.atom;
                float[] aPow = atom.bandPowerTicks();
                int overlap = Math.min(atom.tickCount(), remTicks);
                for (int k = 0; k < overlap; k++) {
                    int rOff = (t + k) * EsdxFormat.SPECTRUM_BINS;
                    int aOff = k * EsdxFormat.SPECTRUM_BINS;
                    for (int b = 0; b < EsdxFormat.SPECTRUM_BINS; b++) {
                        float next = (float) (residual[rOff + b] - bestAlpha * aPow[aOff + b]);
                        residual[rOff + b] = next > 0.0f ? next : 0.0f;
                    }
                }

                int leafId = chosen.candidate.leafId;
                int waveId = chosen.candidate.waveId;
                int eventId = index.leafEventId(leafId);
                float leafVol = Math.max(1e-4f, index.leafVolumeMultiplier(leafId));
                float leafPitch = Math.max(1e-4f, index.leafPitchMultiplier(leafId));
                float canonicalPitch = chosen.candidate.effectivePitch;
                float desiredGain = (float) Math.max(0.04d, Math.min(1.0d, Math.sqrt(bestAlpha)));
                float packetVol = desiredGain / leafVol;
                float packetPitch = ClientSoundMirror.packetPitch(canonicalPitch, leafPitch);
                int attDist = index.leafAttenuationDistance(leafId);
                int playedDurMs = (int) Math.max(20L, Math.round(ClientSoundMirror.playedDurationSeconds(
                        index.waveFrames(waveId), index.waveSampleRate(waveId), canonicalPitch) * 1000.0d));
                float baseFreq = (float) Math.pow(2.0d, effectiveCenterLog2(index, waveId, canonicalPitch));
                float brightness = 1.0f - EsdxFormat.dequantizeUnit(
                        index.descPitchInvariantArray()[index.pitchInvariantOffset(waveId)]);
                byte roleHint = roleHintIndex(index, waveId, baseFreq);
                int sal = Math.max(1, Math.min(100,
                        (int) Math.round(desiredGain * 75.0d) + (isOnset && emittedHere == 0 ? 20 : 0)));

                allVoices.add(new EmittedDictVoice(
                        roleHint,
                        leafId,
                        index.eventKey(eventId),
                        attDist,
                        playedDurMs,
                        leafPitch,
                        leafVol,
                        baseFreq,
                        packetPitch,
                        packetVol,
                        sal,
                        brightness,
                        index.leafSeed(leafId)
                ));
                int endTick = t + Math.max(1, (playedDurMs + 49) / 50);
                recentEmissions.add(new RecentEmission(
                        t,
                        endTick,
                        waveId,
                        chosen.candidate.pitchSixteenth / 32.0d,
                        effectiveCenterLog2(index, waveId, canonicalPitch)
                ));
                emittedHere++;
            }
        }
        tickOffsets[tickCount] = allVoices.size();

        int total = allVoices.size();
        byte[] instrumentIndices = new byte[total];
        int[] variantIds = new int[total];
        String[] soundKeys = new String[total];
        int[] attenuationDistances = new int[total];
        int[] sourceDurationMillis = new int[total];
        float[] soundPitchMultipliers = new float[total];
        float[] soundVolumeMultipliers = new float[total];
        float[] baseFreqsHz = new float[total];
        float[] pitches = new float[total];
        float[] volumes = new float[total];
        byte[] salience = new byte[total];
        float[] brightness = new float[total];
        long[] seeds = new long[total];

        for (int i = 0; i < total; i++) {
            EmittedDictVoice v = allVoices.get(i);
            instrumentIndices[i] = v.roleHint;
            variantIds[i] = v.leafId;
            soundKeys[i] = v.soundKey;
            attenuationDistances[i] = v.attenuationDistance;
            sourceDurationMillis[i] = v.sourceDurationMillis;
            soundPitchMultipliers[i] = v.leafPitchMultiplier;
            soundVolumeMultipliers[i] = v.leafVolumeMultiplier;
            baseFreqsHz[i] = v.baseFreqHz;
            pitches[i] = v.packetPitch;
            volumes[i] = v.packetVol;
            salience[i] = (byte) v.salience;
            brightness[i] = v.brightness;
            seeds[i] = v.seed;
        }

        return new CompiledSfx(
                id,
                durationMillis,
                tickCount,
                (float) refDb,
                sourceSha256,
                CompiledSfx.ANALYZER_VERSION,
                config.compilationOptionsHash(),
                fallbackPalette,
                index.sha256(),
                bankComplete,
                tickOffsets,
                instrumentIndices,
                variantIds,
                soundKeys,
                attenuationDistances,
                sourceDurationMillis,
                soundPitchMultipliers,
                soundVolumeMultipliers,
                baseFreqsHz,
                pitches,
                volumes,
                salience,
                brightness,
                seeds
        );
    }

    /**
     * Finds a replacement dictionary leaf when pitch-shifting pushes a compiled voice outside {@code [0.5, 2.0]}.
     */
    public static @Nullable RevoicedHit revoice(EsdxIndex index,
                                                int origWaveId,
                                                double targetFreqHz,
                                                float subtitlePenalty) {
        if (index == null || index.waveCount() == 0 || !(targetFreqHz > 0.0d)) {
            return null;
        }
        double targetLog2 = Math.log(targetFreqHz) / Math.log(2.0d);
        byte[] invArr = index.descPitchInvariantArray();
        int origOff = origWaveId >= 0 && origWaveId < index.waveCount()
                ? index.pitchInvariantOffset(origWaveId)
                : -1;

        int bestLeaf = -1;
        float bestEffPitch = 1.0f;
        double bestScore = Double.NEGATIVE_INFINITY;

        int wc = index.waveCount();
        for (int w = 0; w < wc; w++) {
            if (index.waveDeniedGameplay(w) || index.waveIsStereo(w) || index.waveFrames(w) <= 0) {
                continue;
            }
            double waveRefLog2 = waveReferenceLog2(index, w);
            double centerFreq = Math.pow(2.0d, waveRefLog2);
            double desiredEff = targetFreqHz / Math.max(20.0d, centerFreq);
            if (desiredEff < ClientSoundMirror.MIN_EFFECTIVE_PITCH * 0.95d
                    || desiredEff > ClientSoundMirror.MAX_EFFECTIVE_PITCH * 1.05d) {
                continue;
            }
            float effPitch = (float) Math.max(
                    ClientSoundMirror.MIN_EFFECTIVE_PITCH,
                    Math.min(ClientSoundMirror.MAX_EFFECTIVE_PITCH, desiredEff));
            int leaf = pickBestLeafForPitch(index, w, effPitch, subtitlePenalty);
            if (leaf < 0) {
                continue;
            }
            double pitchDist = Math.abs(targetLog2 - (waveRefLog2 + Math.log(effPitch) / Math.log(2.0d)));
            double shapeDist = origOff >= 0
                    ? pitchInvariantDistance(invArr, origOff, invArr, index.pitchInvariantOffset(w))
                    : 0.0d;
            boolean hasSub = index.eventHasSubtitle(index.leafEventId(leaf));
            double score = (1.0d / (1.0d + pitchDist * 2.0d + shapeDist * 0.5d))
                    * GameplaySignalFilter.subtitleScoreMultiplier(hasSub, subtitlePenalty);
            if (score > bestScore) {
                bestScore = score;
                bestLeaf = leaf;
                bestEffPitch = effPitch;
            }
        }
        if (bestLeaf < 0) {
            return null;
        }
        int w = index.leafWaveId(bestLeaf);
        float leafPitch = Math.max(1e-4f, index.leafPitchMultiplier(bestLeaf));
        float leafVol = Math.max(1e-4f, index.leafVolumeMultiplier(bestLeaf));
        float packetPitch = ClientSoundMirror.packetPitch(bestEffPitch, leafPitch);
        int durMs = (int) Math.max(20L, Math.round(ClientSoundMirror.playedDurationSeconds(
                index.waveFrames(w), index.waveSampleRate(w), bestEffPitch) * 1000.0d));
        return new RevoicedHit(
                bestLeaf,
                index.eventKey(index.leafEventId(bestLeaf)),
                packetPitch,
                leafPitch,
                leafVol,
                index.leafAttenuationDistance(bestLeaf),
                durMs,
                index.leafSeed(bestLeaf)
        );
    }

    /**
     * Computes 50 ms tick x 64 1/6-octave band linear power array using the canonical 2048-FFT STFT grid.
     */
    static float[] computeTickBandPower(float[] samples24k, int tickCount) {
        float[] out = new float[tickCount * EsdxFormat.SPECTRUM_BINS];
        double[] real = new double[FFT_SIZE];
        double[] imag = new double[FFT_SIZE];
        int halfBins = FFT_SIZE / 2 + 1;
        double[] magSq = new double[halfBins];
        double scale = FFT_SIZE * 0.5d;
        double normInv = 1.0d / (scale * scale);
        int n = samples24k.length;
        int half = FFT_SIZE / 2;

        for (int t = 0; t < tickCount; t++) {
            int outOff = t * EsdxFormat.SPECTRUM_BINS;
            for (int sub = 0; sub < HOPS_PER_TICK; sub++) {
                int h = t * HOPS_PER_TICK + sub;
                int center = h * HOP_SAMPLES + (HOP_SAMPLES / 2);
                int start = center - half;
                for (int i = 0; i < FFT_SIZE; i++) {
                    int idx = start + i;
                    real[i] = (idx >= 0 && idx < n) ? samples24k[idx] * HANN[i] : 0.0d;
                    imag[i] = 0.0d;
                }
                FastFourierTransform.fft(real, imag);
                for (int k = 1; k < halfBins; k++) {
                    magSq[k] = (real[k] * real[k] + imag[k] * imag[k]) * normInv;
                }
                for (int b = 0; b < EsdxFormat.SPECTRUM_BINS; b++) {
                    int kLo = BAND_LO_BIN[b];
                    if (kLo < 0) {
                        continue;
                    }
                    int kHi = BAND_HI_BIN[b];
                    double pwr;
                    if (kHi <= kLo + 1) {
                        double exact = BAND_EXACT_BIN[b];
                        int idx = Math.max(1, Math.min(halfBins - 2, (int) Math.floor(exact)));
                        double frac = Math.max(0.0d, Math.min(1.0d, exact - idx));
                        pwr = magSq[idx] * (1.0d - frac) + magSq[idx + 1] * frac;
                    } else {
                        pwr = 0.0d;
                        for (int k = kLo; k <= kHi; k++) {
                            pwr += magSq[k];
                        }
                    }
                    out[outOff + b] += (float) (pwr / HOPS_PER_TICK);
                }
            }
        }
        return out;
    }

    private static @Nullable WaveBankStore.PitchedAtom obtainPitchedAtom(EsdxIndex index,
                                                                        @Nullable WaveBankStore bankStore,
                                                                        int waveId,
                                                                        float effectivePitch,
                                                                        int pitchSixteenth,
                                                                        ClientSoundMirror.ResampleMode resampleMode,
                                                                        BooleanSupplier cancelled) {
        if (bankStore != null) {
            WaveBankStore.PitchedAtom cached = bankStore.getPitchedAtom(waveId, pitchSixteenth);
            if (cached != null) {
                return cached;
            }
            ClientDecodedWave wave = bankStore.getOrDecodeWave(waveId, cancelled);
            if (wave != null) {
                float[] resampled = ClientSoundMirror.resample(wave, effectivePitch, ANALYSIS_RATE, resampleMode);
                if (resampled.length == 0) {
                    return null;
                }
                int ticks = Math.max(1, (resampled.length + TICK_SAMPLES - 1) / TICK_SAMPLES);
                float[] bandPower = computeTickBandPower(resampled, ticks);
                float totalEnergy = sumArray(bandPower);
                WaveBankStore.PitchedAtom atom = new WaveBankStore.PitchedAtom(
                        waveId, pitchSixteenth, effectivePitch, ticks, bandPower, totalEnergy);
                bankStore.putPitchedAtom(atom);
                return atom;
            }
        }
        return synthesizeDescriptorAtom(index, waveId, effectivePitch, pitchSixteenth);
    }

    /**
     * Fail-soft descriptor-domain atom synthesis when Ogg wave bytes are unavailable.
     */
    static WaveBankStore.PitchedAtom synthesizeDescriptorAtom(EsdxIndex index,
                                                              int waveId,
                                                              float effectivePitch,
                                                              int pitchSixteenth) {
        double playedMs = ClientSoundMirror.playedDurationSeconds(
                index.waveFrames(waveId), index.waveSampleRate(waveId), effectivePitch) * 1000.0d;
        if (!(playedMs > 0.0d)) {
            playedMs = index.waveDurationMillis(waveId) / Math.max(0.5d, effectivePitch);
        }
        int ticks = Math.max(1, (int) Math.ceil(playedMs / CompiledSfx.TICK_MILLIS));
        float[] bandPower = new float[ticks * EsdxFormat.SPECTRUM_BINS];

        double shiftBins = EsdxFormat.SPECTRUM_BINS_PER_OCTAVE * (Math.log(effectivePitch) / Math.log(2.0d));
        byte[] specArr = index.descSpectrum64Array();
        int specOff = index.spectrumOffset(waveId);
        double[] srcLin = new double[EsdxFormat.SPECTRUM_BINS];
        double unshiftedSum = 0.0d;
        for (int b = 0; b < EsdxFormat.SPECTRUM_BINS; b++) {
            double p = Math.pow(10.0d, EsdxFormat.dequantizeDb(specArr[specOff + b]) / 10.0d);
            srcLin[b] = p;
            if (BAND_LO_BIN[b] >= 0) {
                unshiftedSum += p;
            }
        }
        double[] baseSpec = new double[EsdxFormat.SPECTRUM_BINS];
        double specSum = 0.0d;
        double overcountWeighted = 0.0d;
        for (int b = 0; b < EsdxFormat.SPECTRUM_BINS; b++) {
            if (BAND_LO_BIN[b] < 0) {
                baseSpec[b] = 0.0d;
                continue;
            }
            double srcPos = b - shiftBins;
            double linPwr;
            if (srcPos < 0.0d || srcPos >= EsdxFormat.SPECTRUM_BINS - 1) {
                linPwr = 0.0d;
            } else {
                int lo = (int) Math.floor(srcPos);
                double frac = srcPos - lo;
                linPwr = srcLin[lo] * (1.0d - frac) + srcLin[lo + 1] * frac;
            }
            baseSpec[b] = linPwr;
            specSum += linPwr;
            overcountWeighted += linPwr * BAND_BIN_OVERCOUNT[b];
        }
        double normDenom = Math.max(EPS, Math.max(unshiftedSum, specSum));
        double effectiveOvercount = specSum > EPS ? (overcountWeighted / specSum) : 1.0d;
        for (int b = 0; b < EsdxFormat.SPECTRUM_BINS; b++) {
            baseSpec[b] /= normDenom;
        }

        double waveRmsLin = Math.pow(10.0d, index.waveRmsDb(waveId) / 10.0d);
        byte[] fullEnv = index.descFullEnv32Array();
        int envOff = index.fullEnvOffset(waveId);
        double[] envLin = new double[EsdxFormat.FULL_ENV_POINTS];
        double envMeanPower = 0.0d;
        for (int p = 0; p < EsdxFormat.FULL_ENV_POINTS; p++) {
            double pLin = Math.pow(10.0d, EsdxFormat.dequantizeDb(fullEnv[envOff + p]) / 10.0d);
            envLin[p] = pLin;
            envMeanPower += pLin;
        }
        envMeanPower = Math.max(1e-4d, envMeanPower / EsdxFormat.FULL_ENV_POINTS);
        double peakPowerLin = (waveRmsLin / envMeanPower) * STFT_PARSEVAL_POWER_FACTOR * effectiveOvercount;
        double hopMs = (double) CompiledSfx.TICK_MILLIS / HOPS_PER_TICK;

        for (int t = 0; t < ticks; t++) {
            double tickPower = 0.0d;
            for (int sub = 0; sub < HOPS_PER_TICK; sub++) {
                double ms = t * (double) CompiledSfx.TICK_MILLIS + (sub + 0.5d) * hopMs;
                if (ms >= playedMs) {
                    continue;
                }
                double pos = (ms / playedMs) * EsdxFormat.FULL_ENV_POINTS - 0.5d;
                double clamped = Math.max(0.0d, Math.min(EsdxFormat.FULL_ENV_POINTS - 1.0d, pos));
                int e0 = (int) Math.floor(clamped);
                int e1 = Math.min(EsdxFormat.FULL_ENV_POINTS - 1, e0 + 1);
                double frac = clamped - e0;
                double subEnv = envLin[e0] * (1.0d - frac) + envLin[e1] * frac;
                tickPower += (peakPowerLin * subEnv) / HOPS_PER_TICK;
            }
            int off = t * EsdxFormat.SPECTRUM_BINS;
            for (int b = 0; b < EsdxFormat.SPECTRUM_BINS; b++) {
                bandPower[off + b] = (float) (tickPower * baseSpec[b]);
            }
        }
        return new WaveBankStore.PitchedAtom(
                waveId, pitchSixteenth, effectivePitch, ticks, bandPower, sumArray(bandPower));
    }

    private static float sumArray(float[] arr) {
        double sum = 0.0d;
        for (float v : arr) {
            sum += v;
        }
        return (float) sum;
    }

    private static float tickEnergy(float[] bandPower, int tick) {
        int off = tick * EsdxFormat.SPECTRUM_BINS;
        double sum = 0.0d;
        for (int b = 0; b < EsdxFormat.SPECTRUM_BINS; b++) {
            sum += bandPower[off + b];
        }
        return (float) sum;
    }

    private static double[] residualSpectrumNorm(float[] residual, int tick) {
        double[] out = new double[EsdxFormat.SPECTRUM_BINS];
        int off = tick * EsdxFormat.SPECTRUM_BINS;
        double norm = 0.0d;
        for (int b = 0; b < EsdxFormat.SPECTRUM_BINS; b++) {
            double v = Math.sqrt(Math.max(0.0d, residual[off + b]));
            out[b] = v;
            norm += v * v;
        }
        norm = Math.sqrt(Math.max(EPS, norm));
        for (int b = 0; b < EsdxFormat.SPECTRUM_BINS; b++) {
            out[b] /= norm;
        }
        return out;
    }

    private static double shiftedSpectrumCosine(EsdxIndex index, int waveId, float effectivePitch, double[] targetNorm) {
        double shiftBins = EsdxFormat.SPECTRUM_BINS_PER_OCTAVE * (Math.log(effectivePitch) / Math.log(2.0d));
        byte[] specArr = index.descSpectrum64Array();
        int specOff = index.spectrumOffset(waveId);
        double dot = 0.0d;
        double candNorm = 0.0d;
        for (int b = 0; b < EsdxFormat.SPECTRUM_BINS; b++) {
            double srcPos = b - shiftBins;
            double v;
            if (srcPos < 0.0d || srcPos >= EsdxFormat.SPECTRUM_BINS - 1) {
                v = 0.0d;
            } else {
                int lo = (int) Math.floor(srcPos);
                double frac = srcPos - lo;
                double d0 = EsdxFormat.dequantizeDb(specArr[specOff + lo]);
                double d1 = EsdxFormat.dequantizeDb(specArr[specOff + lo + 1]);
                double db = d0 * (1.0d - frac) + d1 * frac;
                v = Math.pow(10.0d, db / 20.0d);
            }
            dot += v * targetNorm[b];
            candNorm += v * v;
        }
        return dot / Math.sqrt(Math.max(EPS, candNorm));
    }

    private static double headEnvelopeCorrelation(EsdxIndex index,
                                                  int waveId,
                                                  float effectivePitch,
                                                  byte[] targetHeadEnv,
                                                  int compareFrames) {
        byte[] headArr = index.descHeadEnv256Array();
        int headOff = index.headEnvOffset(waveId);
        double dot = 0.0d;
        double normA = 0.0d;
        double normB = 0.0d;
        int frames = Math.min(EsdxFormat.HEAD_FRAMES, Math.max(1, compareFrames));
        for (int f = 0; f < frames; f++) {
            int srcFrame = Math.min(EsdxFormat.HEAD_FRAMES - 1, Math.max(0, Math.round(f * effectivePitch)));
            int tRow = f * EsdxFormat.HEAD_BANDS;
            int sRow = headOff + srcFrame * EsdxFormat.HEAD_BANDS;
            for (int b = 0; b < EsdxFormat.HEAD_BANDS; b++) {
                double a = (targetHeadEnv[tRow + b] & 0xFF) / 255.0d;
                double c = (headArr[sRow + b] & 0xFF) / 255.0d;
                dot += a * c;
                normA += a * a;
                normB += c * c;
            }
        }
        double denom = Math.sqrt(Math.max(EPS, normA * normB));
        return dot / denom;
    }

    static double waveReferenceLog2(EsdxIndex index, int waveId) {
        float f0Conf = EsdxFormat.dequantizeUnit(
                index.descPitchInvariantArray()[index.pitchInvariantOffset(waveId) + 5]);
        if (f0Conf >= 0.35f && index.descLogF0(waveId) > 0.0f) {
            return index.descLogF0(waveId);
        }
        return index.descLogCentroid(waveId);
    }

    private static double effectiveCenterLog2(EsdxIndex index, int waveId, float effectivePitch) {
        return waveReferenceLog2(index, waveId) + (Math.log(Math.max(0.1d, effectivePitch)) / Math.log(2.0d));
    }

    private static double[] extractResidualPeakLog2Hz(float[] segSamples,
                                                      float[] residual,
                                                      float[] targetBandPower,
                                                      int tick,
                                                      int maxPeaks) {
        if (segSamples.length == 0) {
            return new double[0];
        }
        double[] real = new double[FFT_SIZE];
        double[] imag = new double[FFT_SIZE];
        int center = Math.min(segSamples.length / 2, FFT_SIZE / 2);
        int start = center - (FFT_SIZE / 2);
        for (int i = 0; i < FFT_SIZE; i++) {
            int idx = start + i;
            real[i] = (idx >= 0 && idx < segSamples.length) ? segSamples[idx] * HANN[i] : 0.0d;
        }
        FastFourierTransform.fft(real, imag);

        int halfBins = FFT_SIZE / 2 + 1;
        double binHz = (double) ANALYSIS_RATE / FFT_SIZE;
        double minSpecLog2 = Math.log(EsdxFormat.MIN_SPECTRUM_HZ) / Math.log(2.0d);
        int tOff = tick * EsdxFormat.SPECTRUM_BINS;

        double[] weightedMag = new double[halfBins];
        for (int k = 1; k < halfBins; k++) {
            double f = k * binHz;
            if (f < 40.0d || f > 11_000.0d) {
                continue;
            }
            double p = real[k] * real[k] + imag[k] * imag[k];
            int specBin = Math.max(0, Math.min(EsdxFormat.SPECTRUM_BINS - 1,
                    (int) Math.round(((Math.log(f) / Math.log(2.0d)) - minSpecLog2) * EsdxFormat.SPECTRUM_BINS_PER_OCTAVE)));
            double origB = targetBandPower[tOff + specBin];
            double resB = residual[tOff + specBin];
            double ratio = origB > 1e-15d ? Math.max(0.0d, Math.min(1.0d, resB / origB)) : 1.0d;
            weightedMag[k] = Math.sqrt(p * ratio);
        }

        double[] peakLog2 = new double[maxPeaks];
        double[] peakVal = new double[maxPeaks];
        int found = 0;
        for (int k = 2; k < halfBins - 1; k++) {
            double v = weightedMag[k];
            if (!(v > weightedMag[k - 1] && v >= weightedMag[k + 1] && v > 0.0d)) {
                continue;
            }
            double interpHz = parabolicPeakHz(weightedMag, k, binHz);
            double log2F = Math.log(interpHz) / Math.log(2.0d);
            // Merge or skip if within ~2.2 semitones of an existing stronger peak
            boolean merged = false;
            for (int p = 0; p < found; p++) {
                if (Math.abs(peakLog2[p] - log2F) < 0.18d) {
                    if (v > peakVal[p]) {
                        peakVal[p] = v;
                        peakLog2[p] = log2F;
                    }
                    merged = true;
                    break;
                }
            }
            if (merged) {
                continue;
            }
            if (found < maxPeaks) {
                peakLog2[found] = log2F;
                peakVal[found] = v;
                found++;
            } else {
                int minIdx = 0;
                for (int p = 1; p < found; p++) {
                    if (peakVal[p] < peakVal[minIdx]) {
                        minIdx = p;
                    }
                }
                if (v > peakVal[minIdx]) {
                    peakVal[minIdx] = v;
                    peakLog2[minIdx] = log2F;
                }
            }
        }

        // Sort descending by magnitude
        for (int i = 0; i < found; i++) {
            for (int j = i + 1; j < found; j++) {
                if (peakVal[j] > peakVal[i]) {
                    double tv = peakVal[i]; peakVal[i] = peakVal[j]; peakVal[j] = tv;
                    double tf = peakLog2[i]; peakLog2[i] = peakLog2[j]; peakLog2[j] = tf;
                }
            }
        }
        return Arrays.copyOf(peakLog2, found);
    }

    private static double parabolicPeakHz(double[] mag, int k, double binHz) {
        double alpha = Math.log(Math.max(mag[k - 1], EPS));
        double beta = Math.log(Math.max(mag[k], EPS));
        double gamma = Math.log(Math.max(mag[k + 1], EPS));
        double denom = alpha - 2.0d * beta + gamma;
        double delta = Math.abs(denom) > 1e-12d ? 0.5d * (alpha - gamma) / denom : 0.0d;
        delta = Math.max(-0.5d, Math.min(0.5d, delta));
        return (k + delta) * binHz;
    }

    private static double pitchInvariantDistance(byte[] a, byte[] b, int bOff) {
        return pitchInvariantDistance(a, 0, b, bOff);
    }

    private static double pitchInvariantDistance(byte[] a, int aOff, byte[] b, int bOff) {
        double sum = 0.0d;
        // Weighted feature dimensions 0..5 (flatness, HNR, attack*centroid, t20*centroid, dur*f0, f0Confidence)
        final double[] featWeights = {1.8d, 1.5d, 1.2d, 1.2d, 0.8d, 1.4d};
        for (int i = 0; i < 6; i++) {
            double d = ((a[aOff + i] & 0xFF) - (b[bOff + i] & 0xFF)) / 255.0d;
            sum += featWeights[i] * d * d;
        }
        for (int i = 6; i < EsdxFormat.PITCH_INVARIANT_BYTES; i++) {
            double d = ((a[aOff + i] & 0xFF) - (b[bOff + i] & 0xFF)) / 255.0d;
            sum += 0.25d * d * d;
        }
        return sum;
    }

    private static boolean isLeafEligible(EsdxIndex index, int leafId) {
        return (index.leafFlags(leafId) & EsdxFormat.LEAF_STREAM) == 0
                && index.leafSeedAttempt(leafId) >= 0
                && index.leafPitchMultiplier(leafId) > 0.0f
                && index.leafVolumeMultiplier(leafId) > 0.0f
                && !index.eventDeniedGameplay(index.leafEventId(leafId));
    }

    private static int pickBestLeafForPitch(EsdxIndex index, int waveId, float effPitch, float subtitlePenalty) {
        int lStart = index.waveLeafStart(waveId);
        int lEnd = index.waveLeafEnd(waveId);
        int bestLeaf = -1;
        double bestScore = Double.NEGATIVE_INFINITY;
        for (int c = lStart; c < lEnd; c++) {
            int l = index.waveLeafAt(c);
            if (!isLeafEligible(index, l)) {
                continue;
            }
            float pktPitch = ClientSoundMirror.packetPitch(effPitch, index.leafPitchMultiplier(l));
            if (!Float.isFinite(pktPitch) || pktPitch <= 0.0f) {
                continue;
            }
            double pitchScore = 1.0d / (1.0d + Math.abs(Math.log(pktPitch)));
            boolean hasSub = index.eventHasSubtitle(index.leafEventId(l));
            double subMul = GameplaySignalFilter.subtitleScoreMultiplier(hasSub, subtitlePenalty);
            double attBonus = index.leafAttenuationDistance(l) >= 16 ? 1.0d : 0.75d;
            double score = pitchScore * subMul * attBonus;
            if (score > bestScore) {
                bestScore = score;
                bestLeaf = l;
            }
        }
        return bestLeaf;
    }

    private static int quantizeThirtySecondSemitone(float effectivePitch) {
        double semi = 12.0d * (Math.log(effectivePitch) / Math.log(2.0d));
        return (int) Math.round(semi * 32.0d);
    }

    private static byte roleHintIndex(EsdxIndex index, int waveId, float centroidHz) {
        float flatness = EsdxFormat.dequantizeUnit(index.descPitchInvariantArray()[index.pitchInvariantOffset(waveId)]);
        if (flatness >= 0.35f) {
            if (centroidHz < 220.0f) {
                return 6; // basedrum
            }
            if (centroidHz < 3200.0f) {
                return 7; // snare
            }
            return 8; // hat
        }
        if (centroidHz < 130.0f) {
            return 0; // bass
        }
        if (centroidHz < 260.0f) {
            return 1; // guitar
        }
        if (centroidHz < 550.0f) {
            return 2; // harp
        }
        if (centroidHz < 1100.0f) {
            return 4; // flute
        }
        return 5; // chime
    }

    private static void checkCancelled(BooleanSupplier cancelled) {
        if (cancelled != null && cancelled.getAsBoolean()) {
            throw new CancellationException("Dictionary SFX compilation cancelled");
        }
    }

    private record RecentEmission(int tick, int endTick, int waveId, double pitchSemi, double centerLog2) {
    }

    private record Pass2Candidate(int waveId, int leafId, float effectivePitch, int pitchSixteenth, double score, boolean exactAnchor) {
    }

    private record OmpCandidate(Pass2Candidate candidate, WaveBankStore.PitchedAtom atom) {
    }

    private record EmittedDictVoice(
            byte roleHint,
            int leafId,
            String soundKey,
            int attenuationDistance,
            int sourceDurationMillis,
            float leafPitchMultiplier,
            float leafVolumeMultiplier,
            float baseFreqHz,
            float packetPitch,
            float packetVol,
            int salience,
            float brightness,
            long seed
    ) {
    }
}
