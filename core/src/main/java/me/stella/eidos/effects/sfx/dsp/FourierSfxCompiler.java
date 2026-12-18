package me.stella.eidos.effects.sfx.dsp;

import me.stella.eidos.effects.sfx.SfxConfig;
import me.stella.eidos.effects.sfx.SfxId;
import me.stella.eidos.effects.sfx.codec.PcmAudio;
import me.stella.eidos.effects.sfx.codec.PcmNormalizer;
import org.jetbrains.annotations.ApiStatus;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.CancellationException;
import java.util.function.BooleanSupplier;

/**
 * Engine-only multi-resolution Fourier Transform compiler mapping mono PCM audio into an immutable
 * {@link CompiledSfx} sequence of hybrid tonal note-block and percussive/noise vanilla SFX events.
 */
@ApiStatus.Internal
public final class FourierSfxCompiler {

    public static final int SAMPLE_RATE = PcmNormalizer.CANONICAL_SAMPLE_RATE; // 24,000 Hz
    private static final int HOP_SAMPLES = 240; // 10 ms = 100 Hz analysis rate
    private static final int HOPS_PER_TICK = 5;  // 50 ms = 20 Hz Minecraft tick grid

    private static final int TRANSIENT_FFT_SIZE = 512;
    private static final int MAIN_FFT_SIZE = 2048;
    private static final int BASS_DECIMATION = 4; // 6,000 Hz
    private static final int BASS_FFT_SIZE = 2048; // 2.93 Hz bin spacing, 341 ms window
    private static final int BASS_HOP_SAMPLES = HOP_SAMPLES / BASS_DECIMATION; // 60 samples = 10 ms

    private static final double MIN_TONAL_HZ = 44.0d;
    private static final double BASS_CUTOFF_HZ = 185.0d;
    private static final double MAX_TONAL_HZ = 3050.0d;

    private static final int HARMONIC_COUNT = 6;
    private static final double HARMONIC_ALPHA = 0.8d;
    private static final double SOFT_HARMONIC_SUBTRACTION = 0.74d;

    private static final double[] TRANSIENT_HANN = FastFourierTransform.hannWindow(TRANSIENT_FFT_SIZE);
    private static final double[] MAIN_HANN = FastFourierTransform.hannWindow(MAIN_FFT_SIZE);
    private static final double[] BASS_HANN = FastFourierTransform.hannWindow(BASS_FFT_SIZE);

    private static final double EPSILON = 1e-9d;

    private FourierSfxCompiler() {
    }

    public static CompiledSfx compile(SfxId id,
                                      PcmAudio rawPcm,
                                      String sourceSha256,
                                      SfxConfig config,
                                      SfxInstrumentPalette palette,
                                      BooleanSupplier cancelled) {
        Objects.requireNonNull(id, "id cannot be null");
        Objects.requireNonNull(rawPcm, "rawPcm cannot be null");
        Objects.requireNonNull(sourceSha256, "sourceSha256 cannot be null");
        Objects.requireNonNull(config, "config cannot be null");
        Objects.requireNonNull(palette, "palette cannot be null");
        checkCancelled(cancelled);

        PcmAudio canonical = PcmNormalizer.toCanonical(rawPcm, cancelled);
        float[] samples = canonical.samples();
        long maxSamples = Math.max(1L, (SAMPLE_RATE * config.maxDurationMillis()) / 1000L);
        if (samples.length > maxSamples) {
            samples = Arrays.copyOf(samples, (int) maxSamples);
        }
        long durationMillis = (samples.length * 1000L) / SAMPLE_RATE;

        float peak = 0.0f;
        for (float s : samples) {
            float abs = Math.abs(s);
            if (abs > peak) {
                peak = abs;
            }
        }
        if (samples.length == 0 || peak < 1e-5f) {
            return CompiledSfx.empty(id, durationMillis, sourceSha256, config.compilationOptionsHash(), palette);
        }

        int hopCount = Math.max(1, (samples.length + HOP_SAMPLES - 1) / HOP_SAMPLES);
        int tickCount = Math.max(1, (hopCount + HOPS_PER_TICK - 1) / HOPS_PER_TICK);
        float[] bassSamples = FastFourierTransform.decimate(samples, BASS_DECIMATION);

        // Compute clip-level active-frame reference loudness (95th percentile of active 10 ms RMS)
        double[] hopRmsDb = new double[hopCount];
        double[] activeDbs = new double[hopCount];
        int activeCount = 0;
        for (int h = 0; h < hopCount; h++) {
            int start = h * HOP_SAMPLES;
            int end = Math.min(samples.length, start + HOP_SAMPLES);
            double sumSq = 0.0d;
            for (int i = start; i < end; i++) {
                double v = samples[i];
                sumSq += v * v;
            }
            double rms = Math.sqrt(sumSq / Math.max(1, end - start));
            double db = 20.0d * Math.log10(Math.max(rms, EPSILON));
            hopRmsDb[h] = db;
            if (rms > 1e-4d) {
                activeDbs[activeCount++] = db;
            }
        }
        if (activeCount == 0) {
            return CompiledSfx.empty(id, durationMillis, sourceSha256, config.compilationOptionsHash(), palette);
        }
        Arrays.sort(activeDbs, 0, activeCount);
        double refDb = activeDbs[Math.min(activeCount - 1, (int) Math.floor(activeCount * 0.95d))];
        double floorDb = refDb + config.noiseFloorDb();

        // Reusable STFT scratch buffers
        double[] trReal = new double[TRANSIENT_FFT_SIZE];
        double[] trImag = new double[TRANSIENT_FFT_SIZE];
        double[] mainReal = new double[MAIN_FFT_SIZE];
        double[] mainImag = new double[MAIN_FFT_SIZE];
        double[] bassReal = new double[BASS_FFT_SIZE];
        double[] bassImag = new double[BASS_FFT_SIZE];

        double[] trLogMag = new double[TRANSIENT_FFT_SIZE / 2 + 1];
        double[] prevTrLogMag = new double[TRANSIENT_FFT_SIZE / 2 + 1];
        double[] mainMag = new double[MAIN_FFT_SIZE / 2 + 1];
        double[] bassMag = new double[BASS_FFT_SIZE / 2 + 1];

        double[] fluxLow = new double[hopCount];
        double[] fluxMid = new double[hopCount];
        double[] fluxHigh = new double[hopCount];
        double[] centroidLow = new double[hopCount];
        double[] centroidMid = new double[hopCount];
        double[] centroidHigh = new double[hopCount];
        double[] bandEnergyLow = new double[hopCount];
        double[] bandEnergyMid = new double[hopCount];
        double[] bandEnergyHigh = new double[hopCount];
        double[] flatnessAll = new double[hopCount];
        double[] flatnessLow = new double[hopCount];
        double[] flatnessMid = new double[hopCount];
        double[] flatnessSnare = new double[hopCount];
        double[] flatnessHigh = new double[hopCount];

        @SuppressWarnings("unchecked")
        List<CandidateTone>[] hopTones = new List[hopCount];

        double mainCoherentGain = MAIN_FFT_SIZE * 0.5d;
        double bassCoherentGain = BASS_FFT_SIZE * 0.5d;
        double transientBinHz = (double) SAMPLE_RATE / TRANSIENT_FFT_SIZE;
        double mainBinHz = (double) SAMPLE_RATE / MAIN_FFT_SIZE;
        double bassBinHz = (double) (SAMPLE_RATE / BASS_DECIMATION) / BASS_FFT_SIZE;

        for (int h = 0; h < hopCount; h++) {
            if ((h & 15) == 0) {
                checkCancelled(cancelled);
            }
            int centerSample = h * HOP_SAMPLES + (HOP_SAMPLES / 2);

            // 1. Transient 512-FFT (clamp center inside clip when long enough to avoid start/end zero-pad step edges)
            int trHalf = TRANSIENT_FFT_SIZE / 2;
            int trCenter = samples.length >= TRANSIENT_FFT_SIZE
                    ? Math.max(trHalf, Math.min(samples.length - trHalf, centerSample))
                    : centerSample;
            fillCenteredWindow(samples, trCenter, TRANSIENT_FFT_SIZE, TRANSIENT_HANN, trReal, trImag);
            FastFourierTransform.fft(trReal, trImag);
            computeTransientStats(
                    trReal, trImag, transientBinHz,
                    trLogMag, prevTrLogMag,
                    h, fluxLow, fluxMid, fluxHigh,
                    centroidLow, centroidMid, centroidHigh,
                    bandEnergyLow, bandEnergyMid, bandEnergyHigh,
                    flatnessAll, flatnessLow, flatnessMid, flatnessSnare, flatnessHigh
            );
            System.arraycopy(trLogMag, 0, prevTrLogMag, 0, trLogMag.length);

            // 2. Main tonal 2048-FFT & Bass decimated 2048-FFT (clamp window centers inside clip when long enough to avoid boundary step sidelobes)
            int mainHalf = MAIN_FFT_SIZE / 2;
            int mainCenter = samples.length >= MAIN_FFT_SIZE
                    ? Math.max(mainHalf, Math.min(samples.length - mainHalf, centerSample))
                    : centerSample;
            fillCenteredWindow(samples, mainCenter, MAIN_FFT_SIZE, MAIN_HANN, mainReal, mainImag);
            FastFourierTransform.fft(mainReal, mainImag);
            for (int k = 0; k < mainMag.length; k++) {
                mainMag[k] = Math.hypot(mainReal[k], mainImag[k]) / mainCoherentGain;
            }

            int rawBassCenter = h * BASS_HOP_SAMPLES + (BASS_HOP_SAMPLES / 2);
            int bassHalf = BASS_FFT_SIZE / 2;
            int bassCenter = bassSamples.length >= BASS_FFT_SIZE
                    ? Math.max(bassHalf, Math.min(bassSamples.length - bassHalf, rawBassCenter))
                    : rawBassCenter;
            fillCenteredWindow(bassSamples, bassCenter, BASS_FFT_SIZE, BASS_HANN, bassReal, bassImag);
            FastFourierTransform.fft(bassReal, bassImag);
            for (int k = 0; k < bassMag.length; k++) {
                bassMag[k] = Math.hypot(bassReal[k], bassImag[k]) / bassCoherentGain;
            }

            // Exclude strongly broadband/noisy frames unless a tonal peak clearly dominates
            double hopRelDb = hopRmsDb[h] - refDb;
            if (hopRelDb < config.noiseFloorDb()) {
                hopTones[h] = List.of();
                continue;
            }

            hopTones[h] = extractTonalCandidates(
                    mainMag, mainBinHz,
                    bassMag, bassBinHz,
                    flatnessAll[h],
                    config,
                    palette,
                    refDb,
                    floorDb
            );
        }

        // Persistent logical voice tracking & 50 ms tick synthesis
        Map<String, TrackedVoice> trackedVoices = new HashMap<>();
        Map<String, Long> lastTriggerByBucket = new HashMap<>();
        List<EmittedTone> prevTickEmitted = new ArrayList<>();
        long lastPercLowMs = -1000L;
        long lastPercMidMs = -1000L;
        long lastPercHighMs = -1000L;
        long lastNoiseMidMs = -1000L;
        long lastNoiseHighMs = -1000L;

        int[] tickOffsets = new int[tickCount + 1];
        List<PendingVoice> allVoices = new ArrayList<>();

        for (int t = 0; t < tickCount; t++) {
            tickOffsets[t] = allVoices.size();
            long tickMs = t * CompiledSfx.TICK_MILLIS;
            int hopStart = t * HOPS_PER_TICK;
            int hopEnd = Math.min(hopCount, hopStart + HOPS_PER_TICK);

            // Aggregate tonal candidates across the 5 analysis hops in this 50 ms tick, tracking per-hop co-occurrence.
            Map<String, CandidateTone> tickTones = new HashMap<>();
            Map<String, Set<Integer>> hopsSeenByBucket = new HashMap<>();
            double tickMaxEnergyDb = Double.NEGATIVE_INFINITY;
            int peakHop = hopStart;
            for (int h = hopStart; h < hopEnd; h++) {
                if (hopRmsDb[h] > tickMaxEnergyDb) {
                    tickMaxEnergyDb = hopRmsDb[h];
                    peakHop = h;
                }
                for (CandidateTone ct : hopTones[h]) {
                    String key = ct.bucketKey;
                    hopsSeenByBucket.computeIfAbsent(key, ignored -> new HashSet<>()).add(h);
                    CandidateTone prev = tickTones.get(key);
                    if (prev == null || ct.db > prev.db) {
                        tickTones.put(key, ct);
                    }
                }
            }

            // Suppress moving-ridge semitone crossings (different hops within ratio < 1.14) and weak adjacent ghosts
            if (tickTones.size() > 1) {
                List<CandidateTone> byDb = new ArrayList<>(tickTones.values());
                byDb.sort(Comparator.comparingDouble((CandidateTone c) -> c.db).reversed());
                for (int i = 0; i < byDb.size(); i++) {
                    CandidateTone strong = byDb.get(i);
                    if (!tickTones.containsKey(strong.bucketKey)) {
                        continue;
                    }
                    Set<Integer> strongHops = hopsSeenByBucket.get(strong.bucketKey);
                    for (int j = i + 1; j < byDb.size(); j++) {
                        CandidateTone weak = byDb.get(j);
                        if (!tickTones.containsKey(weak.bucketKey)) {
                            continue;
                        }
                        double ratio = Math.max(strong.freqHz, weak.freqHz) / Math.min(strong.freqHz, weak.freqHz);
                        if (ratio < 1.14d) {
                            boolean coOccurred = false;
                            Set<Integer> weakHops = hopsSeenByBucket.get(weak.bucketKey);
                            if (strongHops != null && weakHops != null) {
                                for (Integer h : weakHops) {
                                    if (strongHops.contains(h)) {
                                        coOccurred = true;
                                        break;
                                    }
                                }
                            }
                            if (!coOccurred || weak.db < strong.db - 6.0d) {
                                tickTones.remove(weak.bucketKey);
                            }
                        }
                    }
                }
            }

            // Expire voices that dropped below off-threshold (-40 dB relative to ref, or >= 12 dB below floor)
            double offDb = Math.max(floorDb - 4.0d, refDb - 40.0d);
            List<String> staleKeys = new ArrayList<>();
            for (Map.Entry<String, TrackedVoice> entry : trackedVoices.entrySet()) {
                CandidateTone present = tickTones.get(entry.getKey());
                if (present == null || present.db < offDb) {
                    staleKeys.add(entry.getKey());
                }
            }
            for (String k : staleKeys) {
                trackedVoices.remove(k);
            }

            // Determine which tonal voices need emission in this 50 ms tick (anti-buzz sustain gating)
            List<CandidateTone> sortedTones = new ArrayList<>(tickTones.values());
            sortedTones.sort(Comparator.comparingDouble((CandidateTone c) -> c.salienceScore).reversed());

            List<PendingVoice> tickTonalVoices = new ArrayList<>();
            List<PendingTonalMeta> tickTonalMeta = new ArrayList<>();
            double onsetThresholdDb = Math.max(floorDb + 6.0d, refDb - 32.0d);
            int activeTickPolyphony = Math.max(1, trackedVoices.size());

            for (CandidateTone ct : sortedTones) {
                if (tickTonalVoices.size() >= config.maxTonalVoicesPerTick()) {
                    break;
                }
                TrackedVoice tracked = trackedVoices.get(ct.bucketKey);
                boolean shouldTrigger = false;
                boolean isAttack = false;
                double refreshDeficitScale = 1.0d;

                if (tracked == null) {
                    Long lastBucketTrigger = lastTriggerByBucket.get(ct.bucketKey);
                    boolean cooldownClear = lastBucketTrigger == null || (tickMs - lastBucketTrigger) >= 150L;
                    boolean adjacentRidgeStep = false;
                    for (EmittedTone prev : prevTickEmitted) {
                        double ratio = Math.max(ct.freqHz, prev.freqHz) / Math.min(ct.freqHz, prev.freqHz);
                        if (ratio < 1.12d && (ct.db - prev.db) < 6.0d) {
                            adjacentRidgeStep = true;
                            break;
                        }
                    }
                    if (ct.db >= onsetThresholdDb && cooldownClear && !adjacentRidgeStep) {
                        shouldTrigger = true;
                        isAttack = true;
                    }
                } else {
                    long elapsedSinceTrigger = tickMs - tracked.lastTriggerMs;
                    double tau = Math.max(110.0d, ct.instrument.effectiveDecayMillis(ct.pitch) * 0.45d);
                    double predictedRemainingAmp = tracked.lastEmittedAmp * Math.exp(-Math.max(0.0d, elapsedSinceTrigger) / tau);
                    double polyScaleEst = 1.0d / Math.sqrt(activeTickPolyphony);
                    double targetAmp = dbToLinear(ct.db, floorDb, refDb) * polyScaleEst;
                    double centsMoved = Math.abs(1200.0d * (Math.log(ct.freqHz / tracked.lastFreqHz) / Math.log(2.0d)));
                    tracked.peakSeenDb = Math.max(tracked.peakSeenDb, ct.db);

                    if (elapsedSinceTrigger >= 150L) {
                        if ((ct.db - tracked.prevSeenDb) >= 6.0d) {
                            shouldTrigger = true;
                            isAttack = true;
                        } else if ((durationMillis - tickMs) > 160L && ct.db >= tracked.peakSeenDb - 6.0d) {
                            if (centsMoved >= 70.0d && !config.quantizeSemitones()) {
                                shouldTrigger = true;
                            } else {
                                long minSustainWait = Math.max(160L, Math.round(ct.instrument.effectiveDecayMillis(ct.pitch) * 0.55d));
                                if (elapsedSinceTrigger >= minSustainWait
                                        && targetAmp > predictedRemainingAmp * 1.6d
                                        && ct.db >= onsetThresholdDb) {
                                    double deficitAmp = Math.sqrt(Math.max(0.0d,
                                            targetAmp * targetAmp - predictedRemainingAmp * predictedRemainingAmp));
                                    double ratio = deficitAmp / Math.max(EPSILON, targetAmp);
                                    if (ratio >= 0.25d) {
                                        shouldTrigger = true;
                                        refreshDeficitScale = Math.min(1.0d, ratio);
                                    }
                                }
                            }
                        }
                    }
                    tracked.prevSeenDb = ct.db;
                    tracked.lastEvalMs = tickMs;
                }

                if (shouldTrigger) {
                    float rawVol = computeNormalizedVolume(ct.db, floorDb, refDb, ct.instrument.gainCompensation());
                    if (!isAttack) {
                        rawVol = (float) (rawVol * refreshDeficitScale);
                    }
                    int salience = computeSalience(ct.db, floorDb, refDb, isAttack);
                    PendingVoice pv = new PendingVoice(
                            ct.instrument,
                            (float) ct.freqHz,
                            ct.pitch,
                            rawVol,
                            salience,
                            ct.brightness,
                            deterministicSeed(id, t, ct.instrument.index(), tickTonalVoices.size())
                    );
                    tickTonalVoices.add(pv);
                    tickTonalMeta.add(new PendingTonalMeta(
                            ct.bucketKey, ct.freqHz, ct.db, isAttack,
                            dbToLinear(ct.db, floorDb, refDb), tracked
                    ));
                }
            }

            // Polyphony 1/sqrt(N) power scaling across active voices in this tick & commit post-scale state
            int newVoices = 0;
            for (PendingTonalMeta meta : tickTonalMeta) {
                if (meta.previousTracked == null) {
                    newVoices++;
                }
            }
            int polyN = Math.max(1, Math.max(tickTonalVoices.size(), trackedVoices.size() + newVoices));
            float polyScale = polyN > 1 ? (float) (1.0d / Math.sqrt(polyN)) : 1.0f;
            List<EmittedTone> currentTickEmitted = new ArrayList<>(tickTonalVoices.size());
            for (int i = 0; i < tickTonalVoices.size(); i++) {
                PendingVoice pv = tickTonalVoices.get(i);
                PendingTonalMeta meta = tickTonalMeta.get(i);
                float scaledVol = Math.max(0.05f, pv.volume * polyScale);
                if (!meta.isAttack && meta.previousTracked != null) {
                    scaledVol = Math.min(scaledVol, meta.previousTracked.initialAttackVol);
                }
                tickTonalVoices.set(i, pv.withVolume(scaledVol));

                double postScaleAmp = meta.linearAmp * polyScale;
                float attackCap = meta.isAttack || meta.previousTracked == null
                        ? scaledVol
                        : meta.previousTracked.initialAttackVol;
                double effectiveTrackedAmp = meta.isAttack || meta.previousTracked == null
                        ? postScaleAmp
                        : Math.min(postScaleAmp, Math.hypot(
                                meta.previousTracked.lastEmittedAmp * Math.exp(-Math.max(0.0d, tickMs - meta.previousTracked.lastTriggerMs)
                                        / Math.max(110.0d, pv.instrument.effectiveDecayMillis(pv.pitch) * 0.45d)),
                                postScaleAmp));
                trackedVoices.put(meta.bucketKey, new TrackedVoice(
                        meta.freqHz, meta.db, meta.db, effectiveTrackedAmp, attackCap, tickMs, tickMs
                ));
                lastTriggerByBucket.put(meta.bucketKey, tickMs);
                currentTickEmitted.add(new EmittedTone(meta.freqHz, meta.db));
            }
            prevTickEmitted = currentTickEmitted;

            // Percussive & residual noise triggers across the 5 hops
            List<PendingVoice> tickPercVoices = new ArrayList<>();
            if (config.transientSensitivity() > 0.0f && config.maxPercussiveVoicesPerTick() > 0) {
                double sens = config.transientSensitivity();
                // Pick the strongest onset hop within [hopStart, hopEnd) for each band
                int bestLowHop = -1;
                double bestLowFlux = 0.0d;
                int bestMidHop = -1;
                double bestMidFlux = 0.0d;
                int bestHighHop = -1;
                double bestHighFlux = 0.0d;

                for (int h = hopStart; h < hopEnd; h++) {
                    double lowThresh = adaptiveMedian(fluxLow, h, 8) * (1.8d / sens) + (0.18d / sens);
                    double midThresh = adaptiveMedian(fluxMid, h, 8) * (1.8d / sens) + (0.28d / sens);
                    double highThresh = adaptiveMedian(fluxHigh, h, 8) * (1.8d / sens) + (0.25d / sens);
                    if (fluxLow[h] > lowThresh && fluxLow[h] > bestLowFlux && bandEnergyLow[h] > 1e-4d) {
                        bestLowFlux = fluxLow[h];
                        bestLowHop = h;
                    }
                    if (fluxMid[h] > midThresh && fluxMid[h] > bestMidFlux && bandEnergyMid[h] > 1e-4d) {
                        bestMidFlux = fluxMid[h];
                        bestMidHop = h;
                    }
                    if (fluxHigh[h] > highThresh && fluxHigh[h] > bestHighFlux && bandEnergyHigh[h] > 1e-4d) {
                        bestHighFlux = fluxHigh[h];
                        bestHighHop = h;
                    }
                }

                double percMinDb = Math.max(floorDb + 6.0d, refDb - 24.0d);

                // Low impact -> basedrum (reject clean tonal mid-chord mainlobe leakage)
                if (bestLowHop >= 0 && palette.lowPercussive() != null && (tickMs - lastPercLowMs) >= 100L) {
                    boolean sufficientLowShare = bandEnergyLow[bestLowHop] >= (bandEnergyMid[bestLowHop] + bandEnergyHigh[bestLowHop]) * 0.25d;
                    boolean genuineLowImpact = sufficientLowShare && (flatnessLow[bestLowHop] >= 0.18d
                            || flatnessAll[bestLowHop] >= 0.22d
                            || (trackedVoices.isEmpty() && tickTonalVoices.isEmpty()));
                    if (genuineLowImpact) {
                        SfxInstrument bd = palette.lowPercussive();
                        double db = 20.0d * Math.log10(Math.max(Math.sqrt(bandEnergyLow[bestLowHop]), EPSILON));
                        if (db >= percMinDb) {
                            float pitch = bd.pitchForFrequency(centroidLow[bestLowHop]);
                            float vol = computeNormalizedVolume(db, floorDb, refDb, bd.gainCompensation());
                            tickPercVoices.add(new PendingVoice(
                                    bd, (float) centroidLow[bestLowHop], pitch, vol,
                                    Math.min(100, computeSalience(db, floorDb, refDb, true) + 5),
                                    0.2f, deterministicSeed(id, t, bd.index(), 0)
                            ));
                            lastPercLowMs = tickMs;
                        }
                    }
                }

                // Mid snare / broadband crack (require genuine broadband mid or snare-wire 500..3200 Hz flatness)
                if (bestMidHop >= 0 && palette.midPercussive() != null && (tickMs - lastPercMidMs) >= 100L) {
                    if (flatnessMid[bestMidHop] >= 0.24d || flatnessSnare[bestMidHop] >= 0.32d) {
                        SfxInstrument snare = palette.midPercussive();
                        double db = 20.0d * Math.log10(Math.max(Math.sqrt(bandEnergyMid[bestMidHop]), EPSILON));
                        if (db >= percMinDb) {
                            float pitch = snare.pitchForFrequency(centroidMid[bestMidHop]);
                            float vol = computeNormalizedVolume(db, floorDb, refDb, snare.gainCompensation());
                            tickPercVoices.add(new PendingVoice(
                                    snare, (float) centroidMid[bestMidHop], pitch, vol,
                                    computeSalience(db, floorDb, refDb, true),
                                    0.6f, deterministicSeed(id, t, snare.index(), 1)
                            ));
                            lastPercMidMs = tickMs;
                        }
                    }
                } else if (palette.midPercussive() != null && flatnessMid[peakHop] >= 0.52d
                        && (tickMs - lastNoiseMidMs) >= 220L && (tickMs - lastPercMidMs) >= 180L) {
                    // Sustained broadband mid noise (wind/whoosh) -> sparse low-gain texture
                    SfxInstrument snare = palette.midPercussive();
                    double db = 20.0d * Math.log10(Math.max(Math.sqrt(bandEnergyMid[peakHop]), EPSILON));
                    if (db >= Math.max(floorDb + 8.0d, refDb - 22.0d)) {
                        float pitch = snare.pitchForFrequency(centroidMid[peakHop]);
                        float vol = computeNormalizedVolume(db - 4.0d, floorDb, refDb, snare.gainCompensation() * 0.65f);
                        tickPercVoices.add(new PendingVoice(
                                snare, (float) centroidMid[peakHop], pitch, vol,
                                computeSalience(db, floorDb, refDb, false),
                                0.55f, deterministicSeed(id, t, snare.index(), 2)
                        ));
                        lastNoiseMidMs = tickMs;
                    }
                }

                // High hat / air / sparkle (require broadband high-frequency flatness, never clean harmonic lines)
                if (bestHighHop >= 0 && palette.highPercussive() != null && (tickMs - lastPercHighMs) >= 100L) {
                    if (flatnessHigh[bestHighHop] >= 0.30d || flatnessAll[bestHighHop] >= 0.28d) {
                        SfxInstrument hat = palette.highPercussive();
                        double db = 20.0d * Math.log10(Math.max(Math.sqrt(bandEnergyHigh[bestHighHop]), EPSILON));
                        if (db >= percMinDb) {
                            float pitch = hat.pitchForFrequency(centroidHigh[bestHighHop]);
                            float vol = computeNormalizedVolume(db, floorDb, refDb, hat.gainCompensation());
                            tickPercVoices.add(new PendingVoice(
                                    hat, (float) centroidHigh[bestHighHop], pitch, vol,
                                    computeSalience(db, floorDb, refDb, true),
                                    0.9f, deterministicSeed(id, t, hat.index(), 3)
                            ));
                            lastPercHighMs = tickMs;
                        }
                    }
                } else if (palette.highPercussive() != null && flatnessHigh[peakHop] >= 0.55d
                        && (tickMs - lastNoiseHighMs) >= 220L && (tickMs - lastPercHighMs) >= 180L) {
                    SfxInstrument hat = palette.highPercussive();
                    double db = 20.0d * Math.log10(Math.max(Math.sqrt(bandEnergyHigh[peakHop]), EPSILON));
                    if (db >= Math.max(floorDb + 10.0d, refDb - 22.0d)) {
                        float pitch = hat.pitchForFrequency(centroidHigh[peakHop]);
                        float vol = computeNormalizedVolume(db - 5.0d, floorDb, refDb, hat.gainCompensation() * 0.55f);
                        tickPercVoices.add(new PendingVoice(
                                hat, (float) centroidHigh[peakHop], pitch, vol,
                                computeSalience(db, floorDb, refDb, false),
                                0.85f, deterministicSeed(id, t, hat.index(), 4)
                        ));
                        lastNoiseHighMs = tickMs;
                    }
                }
            }

            if (tickPercVoices.size() > config.maxPercussiveVoicesPerTick()) {
                tickPercVoices.sort(Comparator.comparingInt((PendingVoice v) -> v.salience).reversed());
                tickPercVoices = tickPercVoices.subList(0, config.maxPercussiveVoicesPerTick());
            }

            allVoices.addAll(tickTonalVoices);
            allVoices.addAll(tickPercVoices);
        }
        tickOffsets[tickCount] = allVoices.size();

        int total = allVoices.size();
        byte[] instrumentIndices = new byte[total];
        float[] baseFreqsHz = new float[total];
        float[] pitches = new float[total];
        float[] volumes = new float[total];
        byte[] salience = new byte[total];
        float[] brightness = new float[total];
        long[] seeds = new long[total];

        for (int i = 0; i < total; i++) {
            PendingVoice v = allVoices.get(i);
            instrumentIndices[i] = v.instrument.index();
            baseFreqsHz[i] = v.baseFreqHz;
            pitches[i] = v.pitch;
            volumes[i] = v.volume;
            salience[i] = (byte) Math.max(0, Math.min(100, v.salience));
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
                palette,
                tickOffsets,
                instrumentIndices,
                baseFreqsHz,
                pitches,
                volumes,
                salience,
                brightness,
                seeds
        );
    }

    private static List<CandidateTone> extractTonalCandidates(double[] mainMag,
                                                              double mainBinHz,
                                                              double[] bassMag,
                                                              double bassBinHz,
                                                              double overallFlatness,
                                                              SfxConfig config,
                                                              SfxInstrumentPalette palette,
                                                              double refDb,
                                                              double floorDb) {
        // Guard: strong white/pink noise has high spectral flatness -> skip tonal extraction unless clear tonal spike
        double mainPeak = 0.0d;
        double mainSum = 0.0d;
        double mainLogSum = 0.0d;
        double mainPwrSum = 0.0d;
        int loMainBin = Math.max(2, (int) Math.floor(BASS_CUTOFF_HZ / mainBinHz));
        int hiMainBin = Math.min(mainMag.length - 3, (int) Math.ceil(MAX_TONAL_HZ / mainBinHz));
        for (int k = loMainBin; k <= hiMainBin; k++) {
            double m = mainMag[k];
            double pwr = m * m;
            mainPeak = Math.max(mainPeak, m);
            mainSum += m;
            mainLogSum += Math.log(Math.max(pwr, 1e-18d));
            mainPwrSum += pwr;
        }
        int mainCount = Math.max(1, hiMainBin - loMainBin + 1);
        double mainCrest = mainPeak / Math.max(EPSILON, mainSum / mainCount);
        double mainFlatness = spectralFlatness(mainLogSum, mainPwrSum, mainCount);
        if ((overallFlatness > 0.36d && mainCrest < 5.5d)
                || (mainFlatness > 0.30d && mainCrest < 5.5d)) {
            return List.of();
        }

        // Build unified residual magnitude arrays so harmonic subtraction covers both branches
        double[] bassRes = bassMag.clone();
        double[] mainRes = mainMag.clone();

        List<CandidateTone> selected = new ArrayList<>();
        int maxCandidates = Math.min(6, config.maxTonalVoicesPerTick() + 1);
        int bassVoicesSelected = 0;

        for (int round = 0; round < maxCandidates; round++) {
            // Gather local peaks from bass (44..185 Hz) and main (185..3050 Hz)
            List<Double> candidateFreqs = new ArrayList<>();

            int loBass = Math.max(2, (int) Math.floor(MIN_TONAL_HZ / bassBinHz));
            int hiBass = Math.min(bassRes.length - 3, (int) Math.ceil(BASS_CUTOFF_HZ / bassBinHz));
            if (bassVoicesSelected < 1) {
                for (int k = loBass; k <= hiBass; k++) {
                    if (bassRes[k] > bassRes[k - 1] && bassRes[k] >= bassRes[k + 1]) {
                        double db = 20.0d * Math.log10(Math.max(bassRes[k], EPSILON));
                        if (db >= floorDb) {
                            candidateFreqs.add(parabolicFreq(bassRes, k, bassBinHz));
                        }
                    }
                }
            }

            for (int k = loMainBin; k <= hiMainBin; k++) {
                if (mainRes[k] > mainRes[k - 1] && mainRes[k] >= mainRes[k + 1]) {
                    double db = 20.0d * Math.log10(Math.max(mainRes[k], EPSILON));
                    if (db >= floorDb) {
                        double peakHz = parabolicFreq(mainRes, k, mainBinHz);
                        candidateFreqs.add(peakHz);
                        // Add subharmonic f/2 candidate for missing-fundamental robustness
                        double halfHz = peakHz * 0.5d;
                        if (halfHz >= MIN_TONAL_HZ) {
                            candidateFreqs.add(halfHz);
                        }
                    }
                }
            }

            if (candidateFreqs.isEmpty()) {
                break;
            }

            double bestFreq = -1.0d;
            double bestSalience = 0.0d;
            double bestFundMag = 0.0d;
            double bestBrightness = 0.5d;

            for (double f0 : candidateFreqs) {
                if (f0 < MIN_TONAL_HZ || f0 > MAX_TONAL_HZ) {
                    continue;
                }
                if (f0 < BASS_CUTOFF_HZ && bassVoicesSelected >= 1) {
                    continue;
                }
                double fundMag = lookupMagnitude(f0, mainRes, mainBinHz, bassRes, bassBinHz);
                double salience = 0.0d;
                double upperEnergy = 0.0d;
                for (int h = 1; h <= HARMONIC_COUNT; h++) {
                    double hf = f0 * h;
                    if (hf > 8000.0d) {
                        break;
                    }
                    double hm = lookupMagnitude(hf, mainRes, mainBinHz, bassRes, bassBinHz);
                    salience += hm / Math.pow(h, HARMONIC_ALPHA);
                    if (h >= 2) {
                        upperEnergy += hm;
                    }
                }
                // Sub-octave guard: reject f/2 candidates unless fundamental or odd harmonics (3f/2, 5f/2) actually exist
                if (fundMag < salience * 0.14d) {
                    double h3 = lookupMagnitude(f0 * 3.0d, mainRes, mainBinHz, bassRes, bassBinHz);
                    double h2 = lookupMagnitude(f0 * 2.0d, mainRes, mainBinHz, bassRes, bassBinHz);
                    if (h3 < h2 * 0.18d) {
                        continue;
                    }
                }
                if (salience > bestSalience) {
                    bestSalience = salience;
                    bestFreq = f0;
                    bestFundMag = Math.max(fundMag, salience * 0.35d);
                    bestBrightness = Math.max(0.0d, Math.min(1.0d, upperEnergy / Math.max(EPSILON, fundMag + upperEnergy)));
                }
            }

            if (bestFreq <= 0.0d) {
                break;
            }
            double db = 20.0d * Math.log10(Math.max(bestFundMag, EPSILON));
            if (db < floorDb) {
                break;
            }

            double finalFreq = bestFreq;
            if (config.quantizeSemitones()) {
                double midi = 69.0d + 12.0d * (Math.log(finalFreq / 440.0d) / Math.log(2.0d));
                finalFreq = 440.0d * Math.pow(2.0d, (Math.round(midi) - 69.0d) / 12.0d);
            }
            double foldedFreq = palette.foldIntoTonalRange(finalFreq);
            SfxInstrument inst = palette.selectTonal(foldedFreq, (float) bestBrightness);
            if (inst == null) {
                break;
            }
            float pitch = inst.pitchForFrequency(foldedFreq);
            long midiBucket = Math.round(69.0d + 12.0d * (Math.log(foldedFreq / 440.0d) / Math.log(2.0d)));
            String bucketKey = inst.index() + ":" + midiBucket;

            boolean duplicate = false;
            for (CandidateTone existing : selected) {
                double ratio = Math.max(existing.freqHz, foldedFreq) / Math.min(existing.freqHz, foldedFreq);
                if (ratio < 1.08d) {
                    duplicate = true;
                    break;
                }
                if (ratio < 1.15d && !hasSpectralValley(existing.freqHz, foldedFreq, mainMag, mainBinHz, bassMag, bassBinHz)) {
                    duplicate = true;
                    break;
                }
            }
            if (!duplicate) {
                selected.add(new CandidateTone(
                        inst, foldedFreq, pitch, db, bestSalience, (float) bestBrightness, bucketKey
                ));
                if (bestFreq < BASS_CUTOFF_HZ) {
                    bassVoicesSelected++;
                }
            }

            // Soft Klapuri-style harmonic subtraction across both branches
            suppressHarmonics(bestFreq, bestFundMag, mainRes, mainBinHz, 2.2d);
            suppressHarmonics(bestFreq, bestFundMag, bassRes, bassBinHz, 2.2d);
        }

        return selected;
    }

    private static boolean hasSpectralValley(double f1,
                                             double f2,
                                             double[] mainMag,
                                             double mainBinHz,
                                             double[] bassMag,
                                             double bassBinHz) {
        double loF = Math.min(f1, f2);
        double hiF = Math.max(f1, f2);
        double[] mag = loF < BASS_CUTOFF_HZ ? bassMag : mainMag;
        double binHz = loF < BASS_CUTOFF_HZ ? bassBinHz : mainBinHz;
        int b1 = Math.max(1, Math.min(mag.length - 1, (int) Math.round(loF / binHz)));
        int b2 = Math.max(1, Math.min(mag.length - 1, (int) Math.round(hiF / binHz)));
        if (b2 - b1 < 2) {
            return false;
        }
        double peakMin = Math.min(mag[b1], mag[b2]);
        double valley = Double.POSITIVE_INFINITY;
        for (int k = b1 + 1; k < b2; k++) {
            if (mag[k] < valley) {
                valley = mag[k];
            }
        }
        return valley < peakMin * 0.50d;
    }

    private static void suppressHarmonics(double f0,
                                          double fundMag,
                                          double[] mag,
                                          double binHz,
                                          double bandwidthBins) {
        for (int h = 1; h <= 24; h++) {
            double hf = f0 * h;
            if (hf > 8000.0d) {
                break;
            }
            double expected = fundMag / Math.pow(h, HARMONIC_ALPHA);
            double strength = (h == 1) ? 0.98d : (h == 2 ? 0.70d : 0.82d);
            double bw = (h == 1) ? Math.max(4.0d, bandwidthBins * 1.9d) : bandwidthBins;
            double centerBin = hf / binHz;
            int lo = Math.max(1, (int) Math.floor(centerBin - bw));
            int hi = Math.min(mag.length - 1, (int) Math.ceil(centerBin + bw));
            for (int k = lo; k <= hi; k++) {
                double dist = Math.abs(k - centerBin) / bw;
                double shape = Math.max(0.0d, 1.0d - (h == 1 ? dist * 0.75d : dist));
                double subtract = expected * strength * shape;
                mag[k] = Math.max(0.0d, mag[k] - subtract);
            }
        }
    }

    private static double lookupMagnitude(double freqHz,
                                          double[] mainMag,
                                          double mainBinHz,
                                          double[] bassMag,
                                          double bassBinHz) {
        if (freqHz < BASS_CUTOFF_HZ) {
            return peakAround(bassMag, freqHz / bassBinHz, 1);
        }
        return peakAround(mainMag, freqHz / mainBinHz, 1);
    }

    private static double peakAround(double[] mag, double exactBin, int radius) {
        int center = (int) Math.round(exactBin);
        int lo = Math.max(1, center - radius);
        int hi = Math.min(mag.length - 1, center + radius);
        double best = 0.0d;
        for (int k = lo; k <= hi; k++) {
            if (mag[k] > best) {
                best = mag[k];
            }
        }
        return best;
    }

    private static double parabolicFreq(double[] mag, int k, double binHz) {
        double alpha = Math.log(Math.max(mag[k - 1], EPSILON));
        double beta = Math.log(Math.max(mag[k], EPSILON));
        double gamma = Math.log(Math.max(mag[k + 1], EPSILON));
        double denom = alpha - 2.0d * beta + gamma;
        double delta = Math.abs(denom) > 1e-12d ? 0.5d * (alpha - gamma) / denom : 0.0d;
        delta = Math.max(-0.5d, Math.min(0.5d, delta));
        return (k + delta) * binHz;
    }

    private static void computeTransientStats(double[] real,
                                              double[] imag,
                                              double binHz,
                                              double[] logMag,
                                              double[] prevLogMag,
                                              int hop,
                                              double[] fluxLow,
                                              double[] fluxMid,
                                              double[] fluxHigh,
                                              double[] centroidLow,
                                              double[] centroidMid,
                                              double[] centroidHigh,
                                              double[] energyLow,
                                              double[] energyMid,
                                              double[] energyHigh,
                                              double[] flatnessAll,
                                              double[] flatnessLow,
                                              double[] flatnessMid,
                                              double[] flatnessSnare,
                                              double[] flatnessHigh) {
        double lowF = 0.0d, midF = 0.0d, highF = 0.0d;
        double lowW = 0.0d, lowWSum = 0.0d, lowESum = 0.0d;
        double midW = 0.0d, midWSum = 0.0d, midESum = 0.0d;
        double highW = 0.0d, highWSum = 0.0d, highESum = 0.0d;

        double allLogSum = 0.0d, allArithSum = 0.0d;
        int allCount = 0;
        double lowLogSum = 0.0d, lowArithSum = 0.0d;
        int lowCount = 0;
        double midLogSum = 0.0d, midArithSum = 0.0d;
        int midCount = 0;
        double snareLogSum = 0.0d, snareArithSum = 0.0d;
        int snareCount = 0;
        double highLogSum = 0.0d, highArithSum = 0.0d;
        int highCount = 0;

        double scale = TRANSIENT_FFT_SIZE * 0.5d;
        for (int k = 1; k < logMag.length; k++) {
            double freq = k * binHz;
            double mag = Math.hypot(real[k], imag[k]) / scale;
            double lmag = Math.log1p(200.0d * mag);
            logMag[k] = lmag;
            double diff = hop == 0 ? lmag : Math.max(0.0d, lmag - prevLogMag[k]);
            double pwr = mag * mag;

            if (freq >= 35.0d && freq <= 11500.0d) {
                allLogSum += Math.log(Math.max(pwr, 1e-18d));
                allArithSum += pwr;
                allCount++;
            }
            if (freq >= 35.0d && freq < 220.0d) {
                lowF += diff;
                lowESum += pwr;
                lowW += freq * pwr;
                lowWSum += pwr;
                lowLogSum += Math.log(Math.max(pwr, 1e-18d));
                lowArithSum += pwr;
                lowCount++;
            } else if (freq >= 220.0d && freq < 3200.0d) {
                midF += diff;
                midESum += pwr;
                midW += freq * pwr;
                midWSum += pwr;
                midLogSum += Math.log(Math.max(pwr, 1e-18d));
                midArithSum += pwr;
                midCount++;
                if (freq >= 500.0d) {
                    snareLogSum += Math.log(Math.max(pwr, 1e-18d));
                    snareArithSum += pwr;
                    snareCount++;
                }
            } else if (freq >= 3200.0d && freq <= 11500.0d) {
                highF += diff;
                highESum += pwr;
                highW += freq * pwr;
                highWSum += pwr;
                highLogSum += Math.log(Math.max(pwr, 1e-18d));
                highArithSum += pwr;
                highCount++;
            }
        }

        fluxLow[hop] = lowF;
        fluxMid[hop] = midF;
        fluxHigh[hop] = highF;
        energyLow[hop] = lowESum;
        energyMid[hop] = midESum;
        energyHigh[hop] = highESum;
        centroidLow[hop] = lowWSum > 1e-14d ? lowW / lowWSum : 90.0d;
        centroidMid[hop] = midWSum > 1e-14d ? midW / midWSum : 900.0d;
        centroidHigh[hop] = highWSum > 1e-14d ? highW / highWSum : 4500.0d;

        flatnessAll[hop] = spectralFlatness(allLogSum, allArithSum, allCount);
        flatnessLow[hop] = spectralFlatness(lowLogSum, lowArithSum, lowCount);
        flatnessMid[hop] = spectralFlatness(midLogSum, midArithSum, midCount);
        flatnessSnare[hop] = spectralFlatness(snareLogSum, snareArithSum, snareCount);
        flatnessHigh[hop] = spectralFlatness(highLogSum, highArithSum, highCount);
    }

    private static double spectralFlatness(double logSum, double arithSum, int count) {
        if (count == 0 || arithSum <= 1e-15d) {
            return 0.0d;
        }
        double geomMean = Math.exp(logSum / count);
        double arithMean = arithSum / count;
        return Math.max(0.0d, Math.min(1.0d, geomMean / Math.max(1e-18d, arithMean)));
    }

    private static double adaptiveMedian(double[] values, int idx, int radius) {
        int lo = Math.max(0, idx - radius);
        int hi = Math.min(values.length - 1, idx + radius);
        int len = hi - lo + 1;
        double[] window = new double[len];
        System.arraycopy(values, lo, window, 0, len);
        Arrays.sort(window);
        return window[len / 2];
    }

    private static void fillCenteredWindow(float[] samples,
                                           int center,
                                           int fftSize,
                                           double[] window,
                                           double[] real,
                                           double[] imag) {
        int half = fftSize / 2;
        int start = center - half;
        for (int i = 0; i < fftSize; i++) {
            int idx = start + i;
            real[i] = (idx >= 0 && idx < samples.length) ? samples[idx] * window[i] : 0.0d;
            imag[i] = 0.0d;
        }
    }

    private static double dbToLinear(double db, double floorDb, double refDb) {
        double norm = Math.max(0.0d, Math.min(1.0d, (db - floorDb) / Math.max(6.0d, refDb - floorDb)));
        return Math.pow(norm, 1.5d);
    }

    private static float computeNormalizedVolume(double db, double floorDb, double refDb, float instrumentGain) {
        double norm = dbToLinear(db, floorDb, refDb);
        float vol = (float) (norm * instrumentGain);
        return Math.max(0.05f, Math.min(1.0f, vol));
    }

    private static int computeSalience(double db, double floorDb, double refDb, boolean isAttack) {
        double norm = Math.max(0.0d, Math.min(1.0d, (db - floorDb) / Math.max(6.0d, refDb - floorDb)));
        int score = (int) Math.round(norm * 75.0d) + (isAttack ? 20 : 0);
        return Math.max(1, Math.min(100, score));
    }

    private static long deterministicSeed(SfxId id, int tick, int instrumentIdx, int voiceSlot) {
        long h = 0x9E3779B97F4A7C15L;
        h ^= id.value().hashCode() * 0xBF58476D1CE4E5B9L;
        h = Long.rotateLeft(h, 27) ^ ((long) tick * 0x94D049BB133111EBL);
        h ^= ((long) instrumentIdx << 16) | (voiceSlot & 0xFFFFL);
        return h;
    }

    private static void checkCancelled(BooleanSupplier cancelled) {
        if (cancelled != null && cancelled.getAsBoolean()) {
            throw new CancellationException("Fourier SFX compilation cancelled");
        }
    }

    private record CandidateTone(
            SfxInstrument instrument,
            double freqHz,
            float pitch,
            double db,
            double salienceScore,
            float brightness,
            String bucketKey
    ) {
    }

    private static final class TrackedVoice {
        final double lastFreqHz;
        double prevSeenDb;
        double peakSeenDb;
        final double lastEmittedAmp;
        final float initialAttackVol;
        final long lastTriggerMs;
        long lastEvalMs;

        TrackedVoice(double lastFreqHz,
                     double prevSeenDb,
                     double peakSeenDb,
                     double lastEmittedAmp,
                     float initialAttackVol,
                     long lastTriggerMs,
                     long lastEvalMs) {
            this.lastFreqHz = lastFreqHz;
            this.prevSeenDb = prevSeenDb;
            this.peakSeenDb = peakSeenDb;
            this.lastEmittedAmp = lastEmittedAmp;
            this.initialAttackVol = initialAttackVol;
            this.lastTriggerMs = lastTriggerMs;
            this.lastEvalMs = lastEvalMs;
        }
    }

    private record EmittedTone(double freqHz, double db) {
    }

    private record PendingTonalMeta(
            String bucketKey,
            double freqHz,
            double db,
            boolean isAttack,
            double linearAmp,
            TrackedVoice previousTracked
    ) {
    }

    private record PendingVoice(
            SfxInstrument instrument,
            float baseFreqHz,
            float pitch,
            float volume,
            int salience,
            float brightness,
            long seed
    ) {
        PendingVoice withVolume(float newVol) {
            return new PendingVoice(instrument, baseFreqHz, pitch, newVol, salience, brightness, seed);
        }
    }
}
