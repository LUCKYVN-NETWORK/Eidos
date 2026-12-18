package me.stella.eidos.effects.sfx.perceptual;

import me.stella.eidos.effects.sfx.SfxConfig;
import me.stella.eidos.effects.sfx.SfxId;
import me.stella.eidos.effects.sfx.codec.PcmAudio;
import me.stella.eidos.effects.sfx.codec.PcmNormalizer;
import me.stella.eidos.effects.sfx.dictionary.ClientSoundMirror;
import me.stella.eidos.effects.sfx.dictionary.DictionarySfxCompiler;
import me.stella.eidos.effects.sfx.dictionary.SyntheticDictionaryFixtures;
import me.stella.eidos.effects.sfx.dictionary.WaveBankStore;
import me.stella.eidos.effects.sfx.dsp.CompiledSfx;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.SplittableRandom;
import java.util.concurrent.atomic.AtomicLong;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Dictionary-backed perceptual corpus suite compiling the 11 representative evaluation clips via
 * {@link DictionarySfxCompiler}, rendering via {@code ClientSoundMirror}, and exporting
 * {@code original.wav}, {@code compiled.wav}, {@code spectrogram.png}, {@code metrics.json}, and
 * {@code events.json} into {@code sfx_lab/iterations/iter-03-p0-fixes/<fixture>/}.
 */
class DictionaryPerceptualCorpusTest {

    private static final int SR = DictionaryPerceptualArtifactWriter.SAMPLE_RATE;
    private static final Path ITER_ROOT = DictionaryPerceptualArtifactWriter.resolveIterationRoot("iter-03-p0-fixes");

    @TempDir
    Path tempDir;

    private record CorpusResult(CompiledSfx compiled, DictionaryPerceptualArtifactWriter.DictionaryMetrics metrics) {
    }

    @Test
    void compileAndRenderElevenFixturePerceptualCorpusThroughDictionaryOmp() throws Exception {
        SyntheticDictionaryFixtures.DictionaryBundle bundle =
                SyntheticDictionaryFixtures.buildRichSyntheticDictionary("1.21.11");
        SfxConfig cfg = SfxConfig.builder().subtitlePenalty(0.15f).build();
        AtomicLong clock = new AtomicLong(1_000L);
        Map<String, PcmAudio> fixtures = buildCorpusFixtures();

        try (WaveBankStore store = new WaveBankStore(
                bundle.index(),
                tempDir.resolve("perceptual-bank"),
                new ByteArrayInputStream(bundle.eswbBytes()),
                false,
                WaveBankStore.FetchMode.LAZY,
                WaveBankStore.DEFAULT_CDN_BASE_URL,
                WaveBankStore.DEFAULT_L1_BYTES,
                WaveBankStore.DEFAULT_L2_BYTES,
                60_000L,
                null,
                clock::get,
                Logger.getLogger("DictPerceptual")
        )) {
            CorpusResult steady = runAndCheck("steady_440hz_2s", fixtures.get("steady_440hz_2s"), cfg, bundle, store, 0.80d);
            CorpusResult square = runAndCheck("square_440hz", fixtures.get("square_440hz"), cfg, bundle, store, 0.75d);
            CorpusResult cmaj = runAndCheck("chord_cmaj_triad", fixtures.get("chord_cmaj_triad"), cfg, bundle, store, 0.70d);
            CorpusResult octave = runAndCheck("octave_chord_c4_c5", fixtures.get("octave_chord_c4_c5"), cfg, bundle, store, 0.70d);
            CorpusResult chirp = runAndCheck("rising_chirp_220_to_880", fixtures.get("rising_chirp_220_to_880"), cfg, bundle, store, 0.45d);
            CorpusResult noise = runAndCheck("white_noise_burst", fixtures.get("white_noise_burst"), cfg, bundle, store, 0.15d);
            CorpusResult kick = runAndCheck("drum_kick", fixtures.get("drum_kick"), cfg, bundle, store, 0.40d);
            CorpusResult snare = runAndCheck("drum_snare", fixtures.get("drum_snare"), cfg, bundle, store, 0.30d);
            CorpusResult chime = runAndCheck("ui_chime_arpeggio", fixtures.get("ui_chime_arpeggio"), cfg, bundle, store, 0.60d);
            CorpusResult sword = runAndCheck("sword_impact", fixtures.get("sword_impact"), cfg, bundle, store, 0.35d);
            CorpusResult magic = runAndCheck("magic_sweep", fixtures.get("magic_sweep"), cfg, bundle, store, 0.40d);

            // Regression gate: bit baseFreqHz within 2% of 440 * effPitch
            assertBitBaseFreqMatchesF0(square.compiled());
            assertBitBaseFreqMatchesF0(steady.compiled());
            assertBitBaseFreqMatchesF0(cmaj.compiled());
            assertBitBaseFreqMatchesF0(octave.compiled());
            assertBitBaseFreqMatchesF0(chirp.compiled());
            assertBitBaseFreqMatchesF0(magic.compiled());

            // Regression gate: pure sine steady_440hz_2s must reject buzzy eidos:synth.bit
            assertEquals(0, steady.metrics().eventHistogram().getOrDefault("eidos:synth.bit", 0),
                    "steady_440hz_2s must not emit eidos:synth.bit, hist=" + steady.metrics().eventHistogram());

            // Regression gate: drum_kick has 0 eidos:synth.snare and 0 kick retriggers < 150 ms
            assertEquals(0, kick.metrics().eventHistogram().getOrDefault("eidos:synth.snare", 0),
                    "drum_kick must not emit eidos:synth.snare, hist=" + kick.metrics().eventHistogram());
            int lastKickTick = Integer.MIN_VALUE;
            for (int t = 0; t < kick.compiled().tickCount(); t++) {
                for (int v = kick.compiled().tickStart(t); v < kick.compiled().tickEnd(t); v++) {
                    if ("eidos:synth.kick".equals(kick.compiled().soundKey(v))) {
                        if (lastKickTick != Integer.MIN_VALUE) {
                            assertTrue((t - lastKickTick) * CompiledSfx.TICK_MILLIS >= 150L,
                                    "drum_kick retriggered kick at dt=" + ((t - lastKickTick) * 50) + "ms");
                        }
                        lastKickTick = t;
                    }
                }
            }

            // Regression gate: magic_sweep emits first voice <= 100 ms & tail < 5%
            int firstMagicTick = firstEmittedTick(magic.compiled());
            assertTrue(firstMagicTick >= 0 && firstMagicTick * CompiledSfx.TICK_MILLIS <= 100L,
                    "magic_sweep first voice too late: " + (firstMagicTick * 50L) + "ms");
            assertTrue(magic.metrics().tailEnergyRatio() < 0.05d,
                    "magic_sweep tailEnergyRatio too high: " + magic.metrics().tailEnergyRatio());

            // Regression gate: tonal pitch error <= 25 cents on steady_440hz_2s, chord_cmaj_triad, ui_chime_arpeggio
            assertTonalVoicesWithinCents("steady_440hz_2s", steady.compiled(), bundle.index(), new double[]{440.0d}, 25.0d);
            assertTonalVoicesWithinCents("chord_cmaj_triad", cmaj.compiled(), bundle.index(),
                    new double[]{261.6256d, 329.6276d, 391.9954d}, 25.0d);
            assertTonalVoicesWithinCents("ui_chime_arpeggio", chime.compiled(), bundle.index(),
                    new double[]{1046.50d, 1318.51d, 1567.98d}, 25.0d);

            // Regression gate: chord_cmaj_triad emits zero eidos:synth.snare and >= 2 distinct pitches at tick 0
            assertEquals(0, cmaj.metrics().eventHistogram().getOrDefault("eidos:synth.snare", 0),
                    "chord_cmaj_triad must not emit eidos:synth.snare, hist=" + cmaj.metrics().eventHistogram());
            java.util.Set<Integer> cmajTick0Pitches = new java.util.HashSet<>();
            for (int v = cmaj.compiled().tickStart(0); v < cmaj.compiled().tickEnd(0); v++) {
                cmajTick0Pitches.add((int) Math.round(cmaj.compiled().baseFreqHz(v)));
            }
            assertTrue(cmajTick0Pitches.size() >= 2,
                    "chord_cmaj_triad must emit >= 2 distinct pitches at tick 0, got: " + cmajTick0Pitches);

            // Regression gate: white_noise_burst broadband voices excluded from tonal weightedFreqHz and <= 1 hat per tick
            assertEquals(0.0d, noise.metrics().weightedFreqHz(), 1e-6d,
                    "Pure broadband clip must not report tonal weightedFreqHz");
            for (int t = 0; t < noise.compiled().tickCount(); t++) {
                int hatsAtTick = 0;
                for (int v = noise.compiled().tickStart(t); v < noise.compiled().tickEnd(t); v++) {
                    if ("eidos:synth.hat".equals(noise.compiled().soundKey(v))) {
                        hatsAtTick++;
                    }
                }
                assertTrue(hatsAtTick <= 1,
                        "white_noise_burst stacked " + hatsAtTick + " hats at tick " + t);
            }
            assertNotNull(snare);
            assertNotNull(sword);
        }
    }

    @Test
    void descriptorOnlyCorpusRunProducesValidOutputForAllElevenFixtures() throws Exception {
        SyntheticDictionaryFixtures.DictionaryBundle bundle =
                SyntheticDictionaryFixtures.buildRichSyntheticDictionary("1.21.11");
        SfxConfig cfg = SfxConfig.builder().subtitlePenalty(0.15f).build();
        AtomicLong clock = new AtomicLong(1_000L);
        Map<String, PcmAudio> fixtures = buildCorpusFixtures();

        try (WaveBankStore renderStore = new WaveBankStore(
                bundle.index(),
                tempDir.resolve("desc-only-render-bank"),
                new ByteArrayInputStream(bundle.eswbBytes()),
                false,
                WaveBankStore.FetchMode.LAZY,
                WaveBankStore.DEFAULT_CDN_BASE_URL,
                WaveBankStore.DEFAULT_L1_BYTES,
                WaveBankStore.DEFAULT_L2_BYTES,
                60_000L,
                null,
                clock::get,
                Logger.getLogger("DescOnlyRender")
        )) {
            for (Map.Entry<String, PcmAudio> entry : fixtures.entrySet()) {
                String name = entry.getKey();
                CompiledSfx compiled = DictionarySfxCompiler.compile(
                        SfxId.shared("desc_" + name), entry.getValue(), "desc-corpus-" + name,
                        cfg, bundle.index(), null, () -> false);
                assertTrue(compiled.isDictionaryBacked(), name + " should be dictionary-backed");
                assertFalse(compiled.bankComplete(), name + " should report bankComplete=false");
                assertTrue(compiled.voiceCount() >= 1, "descriptor-only " + name + " emitted zero voices");
                float[] rendered = DictionaryPerceptualArtifactWriter.renderViaMirror(
                        compiled, bundle.index(), renderStore);
                double sumSq = 0.0d;
                for (float s : rendered) {
                    assertTrue(Float.isFinite(s), "Non-finite sample in descriptor-only " + name);
                    sumSq += (double) s * s;
                }
                double rms = Math.sqrt(sumSq / Math.max(1, rendered.length));
                assertTrue(rms > 0.003d, "descriptor-only " + name + " rendered near-silence: rms=" + rms);
            }
        }
    }

    private static Map<String, PcmAudio> buildCorpusFixtures() {
        Map<String, PcmAudio> map = new LinkedHashMap<>();
        int halfSec = SR / 2;

        // 1. steady_440hz_2s
        map.put("steady_440hz_2s", sine(440.0d, 2.0d, 0.75d));

        // 2. square_440hz
        float[] sq = new float[halfSec];
        for (int i = 0; i < halfSec; i++) {
            double env = Math.min(1.0d, i / 120.0d) * Math.min(1.0d, (halfSec - 1 - i) / 120.0d);
            double ph = (440.0d * i / SR) % 1.0d;
            sq[i] = (float) (0.65d * env * (ph < 0.5d ? 1.0d : -1.0d));
        }
        map.put("square_440hz", new PcmAudio(sq, SR));

        // 3. chord_cmaj_triad
        float[] cmaj = new float[halfSec];
        for (int i = 0; i < halfSec; i++) {
            double t = (double) i / SR;
            double env = Math.min(1.0d, i / 120.0d) * Math.min(1.0d, (halfSec - 1 - i) / 120.0d);
            cmaj[i] = (float) (0.28d * env * (Math.sin(2 * Math.PI * 261.6256d * t)
                    + Math.sin(2 * Math.PI * 329.6276d * t)
                    + Math.sin(2 * Math.PI * 391.9954d * t)));
        }
        map.put("chord_cmaj_triad", new PcmAudio(cmaj, SR));

        // 4. octave_chord_c4_c5
        float[] octave = new float[halfSec];
        for (int i = 0; i < halfSec; i++) {
            double t = (double) i / SR;
            double env = Math.min(1.0d, i / 120.0d) * Math.min(1.0d, (halfSec - 1 - i) / 120.0d);
            octave[i] = (float) (0.40d * env * (Math.sin(2 * Math.PI * 261.6256d * t)
                    + Math.sin(2 * Math.PI * 523.2511d * t)));
        }
        map.put("octave_chord_c4_c5", new PcmAudio(octave, SR));

        // 5. rising_chirp_220_to_880
        float[] chirp = new float[SR];
        double chirpPh = 0.0d;
        for (int i = 0; i < SR; i++) {
            double frac = (double) i / SR;
            double freq = 220.0d * Math.pow(4.0d, frac);
            chirpPh += (2.0d * Math.PI * freq) / SR;
            double env = Math.min(1.0d, i / 120.0d) * Math.min(1.0d, (SR - 1 - i) / 120.0d);
            chirp[i] = (float) (0.75d * env * Math.sin(chirpPh));
        }
        map.put("rising_chirp_220_to_880", new PcmAudio(chirp, SR));

        // 6. white_noise_burst
        SplittableRandom rng = new SplittableRandom(42L);
        float[] noise = new float[halfSec];
        for (int i = 0; i < halfSec; i++) {
            double env = Math.min(1.0d, i / 120.0d) * Math.min(1.0d, (halfSec - 1 - i) / 240.0d);
            noise[i] = (float) (0.55d * env * (rng.nextDouble() * 2.0d - 1.0d));
        }
        map.put("white_noise_burst", new PcmAudio(noise, SR));

        // 7. drum_kick
        float[] kick = new float[halfSec];
        double kickPh = 0.0d;
        for (int i = 0; i < halfSec; i++) {
            double t = (double) i / SR;
            double f = 48.0d + 110.0d * Math.exp(-t / 0.030d);
            kickPh += (2.0d * Math.PI * f) / SR;
            kick[i] = (float) (0.9d * Math.sin(kickPh) * Math.exp(-t / 0.11d));
        }
        map.put("drum_kick", new PcmAudio(kick, SR));

        // 8. drum_snare
        float[] snare = new float[halfSec];
        double lp = 0.0d, prev = 0.0d;
        for (int i = 0; i < halfSec; i++) {
            double t = (double) i / SR;
            double raw = rng.nextDouble() * 2.0d - 1.0d;
            double hp = raw - prev;
            prev = raw;
            lp = lp * 0.55d + hp * 0.45d;
            snare[i] = (float) ((0.75d * lp * Math.exp(-t / 0.08d))
                    + (0.45d * Math.sin(2 * Math.PI * 190.0d * t) * Math.exp(-t / 0.05d)));
        }
        map.put("drum_snare", new PcmAudio(snare, SR));

        // 9. ui_chime_arpeggio
        int chimeN = (int) (SR * 0.65d);
        float[] chime = new float[chimeN];
        double[] notes = {1046.50d, 1318.51d, 1567.98d};
        int[] starts = {0, (int) (SR * 0.15d), (int) (SR * 0.30d)};
        for (int k = 0; k < 3; k++) {
            for (int i = starts[k]; i < chimeN; i++) {
                double dt = (double) (i - starts[k]) / SR;
                double env = Math.min(1.0d, dt / 0.005d) * Math.exp(-dt / 0.18d);
                chime[i] += (float) (0.45d * env * (Math.sin(2 * Math.PI * notes[k] * dt)
                        + 0.25d * Math.sin(4 * Math.PI * notes[k] * dt)));
            }
        }
        map.put("ui_chime_arpeggio", new PcmAudio(chime, SR));

        // 10. sword_impact
        SplittableRandom swordRng = new SplittableRandom(77L);
        int swordN = (int) (SR * 0.55d);
        float[] sword = new float[swordN];
        for (int i = 0; i < swordN; i++) {
            double t = (double) i / SR;
            double sNoise = (swordRng.nextDouble() * 2.0d - 1.0d) * Math.exp(-t / 0.035d) * 0.65d;
            double thump = Math.sin(2 * Math.PI * 115.0d * t) * Math.exp(-t / 0.05d) * 0.55d;
            double ring = (0.35d * Math.sin(2 * Math.PI * 1180.0d * t)
                    + 0.25d * Math.sin(2 * Math.PI * 1940.0d * t)) * Math.exp(-t / 0.16d);
            sword[i] = (float) Math.max(-1.0d, Math.min(1.0d, sNoise + thump + ring));
        }
        map.put("sword_impact", new PcmAudio(sword, SR));

        // 11. magic_sweep
        int magicN = (int) (SR * 0.85d);
        float[] magic = new float[magicN];
        double ph1 = 0.0d, ph2 = 0.0d;
        for (int i = 0; i < magicN; i++) {
            double frac = (double) i / magicN;
            double f1 = 330.0d * Math.pow(3.5d, frac);
            double f2 = 660.0d * Math.pow(3.5d, frac);
            ph1 += (2 * Math.PI * f1) / SR;
            ph2 += (2 * Math.PI * f2) / SR;
            double env = Math.sin(Math.PI * frac);
            double air = (swordRng.nextDouble() * 2.0d - 1.0d) * 0.15d * env;
            magic[i] = (float) (env * (0.45d * Math.sin(ph1) + 0.30d * Math.sin(ph2)) + air);
        }
        map.put("magic_sweep", new PcmAudio(magic, SR));
        return map;
    }

    private static void assertBitBaseFreqMatchesF0(CompiledSfx compiled) {
        for (int v = 0; v < compiled.voiceCount(); v++) {
            if ("eidos:synth.bit".equals(compiled.soundKey(v))) {
                float effPitch = ClientSoundMirror.effectivePitch(
                        compiled.pitch(v), compiled.soundPitchMultiplier(v));
                double expected = 440.0d * effPitch;
                double relErr = Math.abs(compiled.baseFreqHz(v) - expected) / expected;
                assertTrue(relErr <= 0.02d,
                        compiled.id().value() + " bit voice " + v + " baseFreqHz=" + compiled.baseFreqHz(v)
                                + " expected ~" + expected + " (relErr=" + relErr + ")");
            }
        }
    }

    private static int firstEmittedTick(CompiledSfx compiled) {
        for (int t = 0; t < compiled.tickCount(); t++) {
            if (compiled.tickStart(t) < compiled.tickEnd(t)) {
                return t;
            }
        }
        return -1;
    }

    private static void assertTonalVoicesWithinCents(String fixture,
                                                     CompiledSfx compiled,
                                                     me.stella.eidos.effects.sfx.dictionary.EsdxIndex index,
                                                     double[] targetFreqsHz,
                                                     double maxCents) {
        int tonalCount = 0;
        for (int v = 0; v < compiled.voiceCount(); v++) {
            if (!DictionaryPerceptualArtifactWriter.isTonalVoice(compiled, v, index)) {
                continue;
            }
            tonalCount++;
            double f = compiled.baseFreqHz(v);
            double minCents = Double.POSITIVE_INFINITY;
            for (double target : targetFreqsHz) {
                double cents = Math.abs(1200.0d * (Math.log(f / target) / Math.log(2.0d)));
                if (cents < minCents) {
                    minCents = cents;
                }
            }
            assertTrue(minCents <= maxCents,
                    fixture + " voice " + v + " (" + compiled.soundKey(v) + ") baseFreqHz=" + f
                            + " deviated by " + String.format(java.util.Locale.ROOT, "%.1f", minCents)
                            + "c (max " + maxCents + "c)");
        }
        assertTrue(tonalCount >= 1, fixture + " emitted zero tonal voices");
    }

    private static CorpusResult runAndCheck(
            String name,
            PcmAudio raw,
            SfxConfig cfg,
            SyntheticDictionaryFixtures.DictionaryBundle bundle,
            WaveBankStore store,
            double minBandCorrOrChroma) throws IOException {
        PcmAudio canonical = PcmNormalizer.toCanonical(raw, () -> false);
        CompiledSfx compiled = DictionarySfxCompiler.compile(
                SfxId.shared(name), raw, "dict-corpus-" + name, cfg, bundle.index(), store, () -> false);
        assertTrue(compiled.isDictionaryBacked());
        assertTrue(compiled.bankComplete());
        assertTrue(compiled.voiceCount() >= 1, name + " emitted zero voices");

        float[] rendered = DictionaryPerceptualArtifactWriter.renderViaMirror(compiled, bundle.index(), store);
        DictionaryPerceptualArtifactWriter.DictionaryMetrics metrics =
                DictionaryPerceptualArtifactWriter.writeArtifacts(
                        ITER_ROOT, name, canonical.samples(), rendered, compiled, bundle.index());

        assertTrue(metrics.rmsCompiled() > 0.005d, name + " rendered silence: rms=" + metrics.rmsCompiled());
        System.out.printf(java.util.Locale.ROOT,
                "CORPUS %-24s voices=%2d rms=%.4f/%.4f cent=%.0f/%.0f lsd=%.2f(act=%.2f,post=%.2f) tail=%.3f corr=%.4f chroma=%.4f hist=%s%n",
                name, compiled.voiceCount(), metrics.rmsOrig(), metrics.rmsCompiled(),
                metrics.spectralCentroidOrigHz(), metrics.spectralCentroidCompiledHz(),
                metrics.logSpectralDistanceDb(), metrics.activeLogSpectralDistanceDb(),
                metrics.postSourceLogSpectralDistanceDb(), metrics.tailEnergyRatio(),
                metrics.bandEnergyCorrelation(), metrics.chromaCosineSimilarity(), metrics.eventHistogram());
        assertTrue(Math.max(metrics.bandEnergyCorrelation(), metrics.chromaCosineSimilarity()) >= minBandCorrOrChroma,
                name + " similarity too low: bandCorr=" + metrics.bandEnergyCorrelation()
                        + ", chroma=" + metrics.chromaCosineSimilarity());
        return new CorpusResult(compiled, metrics);
    }

    private static PcmAudio sine(double freqHz, double seconds, double amp) {
        int n = (int) Math.round(SR * seconds);
        float[] s = new float[n];
        for (int i = 0; i < n; i++) {
            double env = Math.min(1.0d, i / 120.0d) * Math.min(1.0d, (n - 1 - i) / 120.0d);
            s[i] = (float) (amp * env * Math.sin(2.0d * Math.PI * freqHz * i / SR));
        }
        return new PcmAudio(s, SR);
    }
}
