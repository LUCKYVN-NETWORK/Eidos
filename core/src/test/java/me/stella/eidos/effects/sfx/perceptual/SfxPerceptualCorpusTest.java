package me.stella.eidos.effects.sfx.perceptual;

import me.stella.eidos.effects.sfx.SfxConfig;
import me.stella.eidos.effects.sfx.SfxId;
import me.stella.eidos.effects.sfx.codec.AudioFileDecoder;
import me.stella.eidos.effects.sfx.codec.PcmAudio;
import me.stella.eidos.effects.sfx.codec.PcmNormalizer;
import me.stella.eidos.effects.sfx.dsp.CompiledSfx;
import me.stella.eidos.effects.sfx.dsp.FourierSfxCompiler;
import me.stella.eidos.effects.sfx.dsp.SfxInstrument;
import me.stella.eidos.effects.sfx.dsp.SfxInstrumentPalette;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.InputStream;
import java.util.HashSet;
import java.util.Set;
import java.util.SplittableRandom;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Full perceptual corpus test generating aligned log-frequency spectrogram PNGs, proxy WAVs,
 * {@code metrics.json}, and {@code events.json} in {@code sfx-perceptual/} in the build directory, while
 * enforcing deterministic acoustic CI regression gates.
 */
class SfxPerceptualCorpusTest {

    private static final int SR = OfflineMinecraftSfxRenderer.SAMPLE_RATE;
    private static final SfxConfig CFG = SfxConfig.defaults();
    private static final SfxInstrumentPalette PALETTE = SfxInstrumentPalette.vanillaHybrid();

    private record CorpusResult(CompiledSfx compiled, SpectrogramAndMetricsWriter.Metrics metrics, float[] synth) {
    }

    private static CorpusResult runFixture(String name, PcmAudio raw) throws IOException {
        PcmAudio canonical = PcmNormalizer.toCanonical(raw, () -> false);
        CompiledSfx compiled = FourierSfxCompiler.compile(
                SfxId.shared(name), raw, "corpus-" + name, CFG, PALETTE, () -> false);
        float[] synth = OfflineMinecraftSfxRenderer.render(compiled);
        SpectrogramAndMetricsWriter.Metrics metrics =
                SpectrogramAndMetricsWriter.writeArtifacts(name, canonical.samples(), synth, compiled);
        return new CorpusResult(compiled, metrics, synth);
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

    private static Set<Integer> pitchClasses(CompiledSfx compiled) {
        Set<Integer> pcs = new HashSet<>();
        for (int i = 0; i < compiled.voiceCount(); i++) {
            if (compiled.instrument(i).role() == SfxInstrument.Role.TONAL) {
                double f = compiled.instrument(i).baseFrequencyHz() * compiled.pitch(i);
                int midi = (int) Math.round(69.0d + 12.0d * (Math.log(f / 440.0d) / Math.log(2.0d)));
                pcs.add(Math.floorMod(midi, 12));
            }
        }
        return pcs;
    }

    private static double weightedHzInTickRange(CompiledSfx compiled, int fromTick, int toTick) {
        double sum = 0.0d;
        double w = 0.0d;
        for (int t = Math.max(0, fromTick); t < Math.min(compiled.tickCount(), toTick); t++) {
            for (int v = compiled.tickStart(t); v < compiled.tickEnd(t); v++) {
                SfxInstrument inst = compiled.instrument(v);
                if (inst.role() == SfxInstrument.Role.TONAL) {
                    double f = inst.baseFrequencyHz() * compiled.pitch(v);
                    sum += f * compiled.volume(v);
                    w += compiled.volume(v);
                }
            }
        }
        return w > 1e-6d ? sum / w : 0.0d;
    }

    @Test
    void pureTones110To880HzMatchPitchWithoutBuzz() throws Exception {
        double[] freqs = {110.0d, 220.0d, 440.0d, 880.0d};
        for (double f : freqs) {
            String name = "sine_" + ((int) f) + "hz";
            CorpusResult res = runFixture(name, sine(f, 0.5d, 0.75d));
            assertTrue(res.compiled.voiceCount() >= 1, name + " emitted zero voices");
            assertEquals(0, res.metrics.retriggerViolationsBelow150ms(), name + " buzz retrigger");
            assertTrue(res.metrics.chromaCosineSimilarity() >= 0.85d,
                    name + " chroma similarity too low: " + res.metrics.chromaCosineSimilarity());
            assertEquals(f, res.metrics.weightedTonalHz(), f * 0.08d,
                    name + " weighted tonal Hz off: " + res.metrics.weightedTonalHz());
        }
    }

    @Test
    void steadyTwoSecondToneAvoidsRetriggerBuzz() throws Exception {
        CorpusResult res = runFixture("steady_440hz_2s", sine(440.0d, 2.0d, 0.75d));
        assertEquals(0, res.metrics.retriggerViolationsBelow150ms());
        assertTrue(res.compiled.voiceCount() >= 1 && res.compiled.voiceCount() <= 8,
                "Expected sparse sustain re-voicing, got voiceCount=" + res.compiled.voiceCount());
        assertEquals(440.0d, res.metrics.weightedTonalHz(), 25.0d);
    }

    @Test
    void squareAndSawtoothHarmonicsDoNotFloodGhostPitches() throws Exception {
        int n = SR / 2;
        float[] sq = new float[n];
        float[] saw = new float[n];
        for (int i = 0; i < n; i++) {
            double env = Math.min(1.0d, i / 120.0d) * Math.min(1.0d, (n - 1 - i) / 120.0d);
            double ph440 = (440.0d * i / SR) % 1.0d;
            sq[i] = (float) (0.65d * env * (ph440 < 0.5d ? 1.0d : -1.0d));
            double ph220 = (220.0d * i / SR) % 1.0d;
            saw[i] = (float) (0.65d * env * (2.0d * ph220 - 1.0d));
        }

        CorpusResult sqRes = runFixture("square_440hz", new PcmAudio(sq, SR));
        assertTrue(sqRes.compiled.voiceCount() >= 1);
        assertTrue(sqRes.metrics.chromaCosineSimilarity() >= 0.75d,
                "square_440hz chroma=" + sqRes.metrics.chromaCosineSimilarity());
        assertTrue(pitchClasses(sqRes.compiled).contains(9), "square_440hz missing A4 pitch class");

        CorpusResult sawRes = runFixture("sawtooth_220hz", new PcmAudio(saw, SR));
        assertTrue(sawRes.compiled.voiceCount() >= 1);
        assertTrue(sawRes.metrics.chromaCosineSimilarity() >= 0.70d,
                "sawtooth_220hz chroma=" + sawRes.metrics.chromaCosineSimilarity());
        assertTrue(pitchClasses(sawRes.compiled).contains(9), "sawtooth_220hz missing A3 pitch class");
    }

    @Test
    void cMajorTriadAndGenuineOctaveChordPreserveMultiVoiceChords() throws Exception {
        int n = SR / 2;
        float[] cmaj = new float[n];
        float[] octave = new float[n];
        for (int i = 0; i < n; i++) {
            double t = (double) i / SR;
            double env = Math.min(1.0d, i / 120.0d) * Math.min(1.0d, (n - 1 - i) / 120.0d);
            cmaj[i] = (float) (0.28d * env * (Math.sin(2 * Math.PI * 261.6256d * t)
                    + Math.sin(2 * Math.PI * 329.6276d * t)
                    + Math.sin(2 * Math.PI * 391.9954d * t)));
            octave[i] = (float) (0.40d * env * (Math.sin(2 * Math.PI * 261.6256d * t)
                    + Math.sin(2 * Math.PI * 523.2511d * t)));
        }

        CorpusResult cmajRes = runFixture("chord_cmaj_triad", new PcmAudio(cmaj, SR));
        Set<Integer> triadPcs = pitchClasses(cmajRes.compiled);
        assertTrue(triadPcs.size() >= 2, "C major triad collapsed to single pitch class: " + triadPcs);
        assertTrue(cmajRes.metrics.chromaCosineSimilarity() >= 0.80d,
                "chord_cmaj_triad chroma=" + cmajRes.metrics.chromaCosineSimilarity());

        CorpusResult octRes = runFixture("octave_chord_c4_c5", new PcmAudio(octave, SR));
        int tick0Tonal = 0;
        double minHz = Double.POSITIVE_INFINITY, maxHz = 0.0d;
        for (int v = octRes.compiled.tickStart(0); v < octRes.compiled.tickEnd(0); v++) {
            if (octRes.compiled.instrument(v).role() == SfxInstrument.Role.TONAL) {
                tick0Tonal++;
                double hz = octRes.compiled.instrument(v).baseFrequencyHz() * octRes.compiled.pitch(v);
                minHz = Math.min(minHz, hz);
                maxHz = Math.max(maxHz, hz);
            }
        }
        assertTrue(tick0Tonal >= 2 || octRes.compiled.voiceCount() >= 2,
                "Genuine octave chord was overly suppressed: voices=" + octRes.compiled.voiceCount());
        assertTrue(maxHz >= minHz * 1.75d,
                "Expected octave span (~2x), got minHz=" + minHz + ", maxHz=" + maxHz);
    }

    @Test
    void risingChirpTracksUpwardPitchContour() throws Exception {
        int n = SR;
        float[] chirp = new float[n];
        double phase = 0.0d;
        for (int i = 0; i < n; i++) {
            double frac = (double) i / n;
            double freq = 220.0d * Math.pow(4.0d, frac); // 220 Hz -> 880 Hz
            phase += (2.0d * Math.PI * freq) / SR;
            double env = Math.min(1.0d, i / 120.0d) * Math.min(1.0d, (n - 1 - i) / 120.0d);
            chirp[i] = (float) (0.75d * env * Math.sin(phase));
        }

        CorpusResult res = runFixture("rising_chirp_220_to_880", new PcmAudio(chirp, SR));
        double earlyHz = weightedHzInTickRange(res.compiled, 0, 5);
        double lateHz = weightedHzInTickRange(res.compiled, 14, 20);
        assertTrue(earlyHz > 150.0d && lateHz > earlyHz * 1.8d,
                "Chirp did not track upward: earlyHz=" + earlyHz + ", lateHz=" + lateHz);
    }

    @Test
    void percussionImpulseWhiteNoiseKickSnareHatRouteAppropriately() throws Exception {
        SplittableRandom rng = new SplittableRandom(42L);

        // Isolated impulse
        float[] impulse = new float[SR / 4];
        impulse[120] = 0.95f;
        impulse[121] = -0.60f;
        CorpusResult impRes = runFixture("isolated_impulse", new PcmAudio(impulse, SR));
        assertTrue(impRes.compiled.voiceCount() >= 1 && impRes.compiled.voiceCount() <= 4);

        // White noise burst
        float[] noise = new float[SR / 2];
        for (int i = 0; i < noise.length; i++) {
            double env = Math.min(1.0d, i / 120.0d) * Math.min(1.0d, (noise.length - 1 - i) / 240.0d);
            noise[i] = (float) (0.55d * env * (rng.nextDouble() * 2.0d - 1.0d));
        }
        CorpusResult noiseRes = runFixture("white_noise_burst", new PcmAudio(noise, SR));
        assertTrue(noiseRes.compiled.voiceCount() >= 1);
        int tonalNoiseVoices = 0;
        for (int i = 0; i < noiseRes.compiled.voiceCount(); i++) {
            if (noiseRes.compiled.instrument(i).role() == SfxInstrument.Role.TONAL) {
                tonalNoiseVoices++;
            }
        }
        assertEquals(0, tonalNoiseVoices, "Pure white noise hallucinated tonal voices");

        // Kick drum (140 -> 48 Hz exponential sweep + click)
        float[] kick = new float[SR / 2];
        double ph = 0.0d;
        for (int i = 0; i < kick.length; i++) {
            double t = (double) i / SR;
            double f = 48.0d + 110.0d * Math.exp(-t / 0.030d);
            ph += (2.0d * Math.PI * f) / SR;
            kick[i] = (float) (0.9d * Math.sin(ph) * Math.exp(-t / 0.11d));
        }
        CorpusResult kickRes = runFixture("drum_kick", new PcmAudio(kick, SR));
        assertTrue(kickRes.metrics.instrumentHistogram().containsKey("minecraft:block.note_block.basedrum")
                        || kickRes.metrics.instrumentHistogram().containsKey("minecraft:block.note_block.bass"),
                "Kick histogram unexpected: " + kickRes.metrics.instrumentHistogram());

        // Snare (mid broadband burst + 190 Hz body)
        float[] snare = new float[SR / 2];
        double lp = 0.0d, prev = 0.0d;
        for (int i = 0; i < snare.length; i++) {
            double t = (double) i / SR;
            double raw = rng.nextDouble() * 2.0d - 1.0d;
            double hp = raw - prev;
            prev = raw;
            lp = lp * 0.55d + hp * 0.45d;
            snare[i] = (float) ((0.75d * lp * Math.exp(-t / 0.08d))
                    + (0.45d * Math.sin(2 * Math.PI * 190.0d * t) * Math.exp(-t / 0.05d)));
        }
        CorpusResult snareRes = runFixture("drum_snare", new PcmAudio(snare, SR));
        assertTrue(snareRes.metrics.instrumentHistogram().containsKey("minecraft:block.note_block.snare"),
                "Snare histogram missing snare: " + snareRes.metrics.instrumentHistogram());

        // Hi-hat (high-passed noise > 4 kHz)
        float[] hat = new float[SR / 3];
        double p1 = 0.0d, p2 = 0.0d;
        for (int i = 0; i < hat.length; i++) {
            double t = (double) i / SR;
            double raw = rng.nextDouble() * 2.0d - 1.0d;
            double h1 = raw - p1;
            p1 = raw;
            double h2 = h1 - p2;
            p2 = h1;
            hat[i] = (float) (0.35d * h2 * Math.exp(-t / 0.045d));
        }
        CorpusResult hatRes = runFixture("drum_hat", new PcmAudio(hat, SR));
        assertTrue(hatRes.metrics.instrumentHistogram().containsKey("minecraft:block.note_block.hat"),
                "Hat histogram missing hat: " + hatRes.metrics.instrumentHistogram());
    }

    @Test
    void antiPhaseStereoAndSilenceEdgeCases() throws Exception {
        int n = SR / 2;
        float[] left = new float[n];
        float[] right = new float[n];
        for (int i = 0; i < n; i++) {
            float v = (float) (0.7d * Math.sin(2.0d * Math.PI * 440.0d * i / SR));
            left[i] = v;
            right[i] = -v;
        }
        float[] mono = PcmNormalizer.downmixStereo(left, right, n);
        CorpusResult antiRes = runFixture("antiphase_stereo_440hz", new PcmAudio(mono, SR));
        assertTrue(antiRes.compiled.voiceCount() >= 1);
        assertEquals(440.0d, antiRes.metrics.weightedTonalHz(), 30.0d);

        CorpusResult silRes = runFixture("silence", new PcmAudio(new float[SR / 2], SR));
        assertEquals(0, silRes.compiled.voiceCount());
    }

    @Test
    void realisticGameSfxUiChimeSwordImpactMagicSweepAndFormatParity() throws Exception {
        // 1. UI chime: C6 (1046.5) -> E6 (1318.5) -> G6 (1568.0)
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
        CorpusResult chimeRes = runFixture("ui_chime_arpeggio", new PcmAudio(chime, SR));
        assertTrue(chimeRes.compiled.voiceCount() >= 3);
        assertTrue(chimeRes.metrics.chromaCosineSimilarity() >= 0.80d,
                "ui_chime_arpeggio chroma=" + chimeRes.metrics.chromaCosineSimilarity());

        // 2. Sword impact: metallic ring + impact thud + sharp transient
        SplittableRandom rng = new SplittableRandom(77L);
        int swordN = (int) (SR * 0.55d);
        float[] sword = new float[swordN];
        for (int i = 0; i < swordN; i++) {
            double t = (double) i / SR;
            double noise = (rng.nextDouble() * 2.0d - 1.0d) * Math.exp(-t / 0.035d) * 0.65d;
            double thump = Math.sin(2 * Math.PI * 115.0d * t) * Math.exp(-t / 0.05d) * 0.55d;
            double ring = (0.35d * Math.sin(2 * Math.PI * 1180.0d * t)
                    + 0.25d * Math.sin(2 * Math.PI * 1940.0d * t)) * Math.exp(-t / 0.16d);
            sword[i] = (float) Math.max(-1.0d, Math.min(1.0d, noise + thump + ring));
        }
        CorpusResult swordRes = runFixture("sword_impact", new PcmAudio(sword, SR));
        assertTrue(swordRes.compiled.voiceCount() >= 2);

        // 3. Magic sweep: upward shimmer + bass swell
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
            double air = (rng.nextDouble() * 2.0d - 1.0d) * 0.15d * env;
            magic[i] = (float) (env * (0.45d * Math.sin(ph1) + 0.30d * Math.sin(ph2)) + air);
        }
        CorpusResult magicRes = runFixture("magic_sweep", new PcmAudio(magic, SR));
        assertTrue(magicRes.compiled.voiceCount() >= 3);

        // 4. WAV / MP3 / OGG parity on tone_440 fixtures
        for (String ext : new String[]{"wav", "mp3", "ogg"}) {
            try (InputStream in = SfxPerceptualCorpusTest.class.getResourceAsStream("/sfx/tone_440." + ext)) {
                assertNotNull(in, "Missing /sfx/tone_440." + ext);
                PcmAudio pcm = AudioFileDecoder.decodeBytes(in.readAllBytes(), "tone_440." + ext, 5_000L, () -> false, null);
                CorpusResult fmtRes = runFixture("fixture_tone_440_" + ext, pcm);
                assertTrue(fmtRes.compiled.voiceCount() >= 1);
                assertEquals(440.0d, fmtRes.metrics.weightedTonalHz(), 25.0d,
                        "tone_440." + ext + " weightedHz=" + fmtRes.metrics.weightedTonalHz());
                assertTrue(fmtRes.metrics.chromaCosineSimilarity() >= 0.85d);
            }
        }
    }
}
