package me.stella.eidos.effects.sfx.perceptual;

import me.stella.eidos.effects.sfx.SfxConfig;
import me.stella.eidos.effects.sfx.SfxId;
import me.stella.eidos.effects.sfx.codec.ClientDecodedWave;
import me.stella.eidos.effects.sfx.codec.PcmAudio;
import me.stella.eidos.effects.sfx.codec.PcmNormalizer;
import me.stella.eidos.effects.sfx.dictionary.ClientSoundMirror;
import me.stella.eidos.effects.sfx.dictionary.DictionarySfxCompiler;
import me.stella.eidos.effects.sfx.dictionary.EsdxFormat;
import me.stella.eidos.effects.sfx.dictionary.EsdxIndex;
import me.stella.eidos.effects.sfx.dictionary.EsdxReader;
import me.stella.eidos.effects.sfx.dictionary.WaveBankStore;
import me.stella.eidos.effects.sfx.dsp.CompiledSfx;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;
import java.util.logging.Logger;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Real Minecraft 1.21.11 vanilla dictionary validation suite.
 * <p>
 * Skips cleanly in offline CI when local cooked {@code vanilla.esdx}/{@code vanilla.eswb} assets are absent.
 * When present (under {@code cook-sfx/out/1.21.11/} or {@code sfx_lab/cooked-1.21.11/}), validates leaf
 * reachability, note-block F0 calibration and vanilla wave self-match identity, then compiles the instrument and
 * combat corpus plus a 40-second soundtrack in full-bank and descriptor-only modes while reporting compile latency.
 */
class RealVanillaDictionaryValidationTest {

    private static final int SR = DictionaryPerceptualArtifactWriter.SAMPLE_RATE;
    private static final double[] F_SHARP_OCTAVES = {
            46.2493d, 92.4986d, 184.9972d, 369.9944d, 739.9888d, 1479.9777d, 2959.9554d
    };
    private static final List<String> NOTE_BLOCK_EVENTS = List.of(
            "minecraft:block.note_block.bass",
            "minecraft:block.note_block.harp",
            "minecraft:block.note_block.flute",
            "minecraft:block.note_block.chime",
            "minecraft:block.note_block.bell",
            "minecraft:block.note_block.guitar",
            "minecraft:block.note_block.xylophone",
            "minecraft:block.note_block.iron_xylophone",
            "minecraft:block.note_block.cow_bell",
            "minecraft:block.note_block.didgeridoo",
            "minecraft:block.note_block.bit",
            "minecraft:block.note_block.banjo",
            "minecraft:block.note_block.pling",
            "minecraft:block.note_block.basedrum",
            "minecraft:block.note_block.snare",
            "minecraft:block.note_block.hat"
    );

    @TempDir
    Path tempDir;

    private record CookedPaths(Path esdx, Path eswb) {
    }

    private static CookedPaths locateCooked12111() {
        List<Path> candidates = List.of(
                Path.of("cook-sfx/out/1.21.11"),
                Path.of("../cook-sfx/out/1.21.11"),
                Path.of("sfx_lab/cooked-1.21.11"),
                Path.of("../sfx_lab/cooked-1.21.11")
        );
        for (Path dir : candidates) {
            Path esdx = dir.resolve("vanilla.esdx");
            Path eswb = dir.resolve("vanilla.eswb");
            if (Files.isRegularFile(esdx) && Files.isRegularFile(eswb)) {
                return new CookedPaths(esdx.toAbsolutePath().normalize(), eswb.toAbsolutePath().normalize());
            }
        }
        return null;
    }

    @Test
    void validateRealVanilla12111DictionaryCalibrationAndSelfMatch() throws Exception {
        CookedPaths paths = locateCooked12111();
        Assumptions.assumeTrue(paths != null,
                "Local cooked 1.21.11 vanilla.esdx + vanilla.eswb not present; skipping real-vanilla validation");

        EsdxIndex index = EsdxReader.read(paths.esdx());
        assertEquals("1.21.11", index.mcVersion());
        assertTrue(index.eventCount() > 500, "Expected >500 vanilla events, got " + index.eventCount());
        assertTrue(index.waveCount() > 1000, "Expected >1000 vanilla waves, got " + index.waveCount());

        // (a) 100% leaf reachability & seed validity across entire index
        int validSeedLeaves = 0;
        int maxAttempt = 0;
        int unitWeightFlatChecked = 0;
        for (int l = 0; l < index.leafCount(); l++) {
            int attempt = index.leafSeedAttempt(l);
            assertTrue(attempt >= 0, "Leaf " + l + " has negative seedAttempt=" + attempt);
            int evId = index.leafEventId(l);
            assertTrue(evId >= 0 && evId < index.eventCount());
            int wId = index.leafWaveId(l);
            assertTrue(wId >= 0 && wId < index.waveCount());
            validSeedLeaves++;
            if (attempt > maxAttempt) {
                maxAttempt = attempt;
            }
            if (index.eventLeafCount(evId) == 1 && index.eventTotalWeight(evId) == 1) {
                int resolved = DictionaryPerceptualArtifactWriter.resolveLeafViaMirror(
                        index, index.eventKey(evId), index.leafSeed(l));
                assertEquals(l, resolved);
                unitWeightFlatChecked++;
            }
        }
        System.out.printf(Locale.ROOT,
                "VANILLA_INDEX mc=%s events=%d leaves=%d waves=%d validSeedLeaves=%d/%d singleLeafExact=%d maxAttempt=%d%n",
                index.mcVersion(), index.eventCount(), index.leafCount(), index.waveCount(),
                validSeedLeaves, index.leafCount(), unitWeightFlatChecked, maxAttempt);
        assertEquals(index.leafCount(), validSeedLeaves);

        // (b) F0 calibration on minecraft:block.note_block.* instruments
        byte[] inv = index.descPitchInvariantArray();
        int pitchedChecked = 0;
        int tightFSharpMatches = 0;
        for (String evKey : NOTE_BLOCK_EVENTS) {
            int evId = index.findEvent(evKey);
            if (evId < 0 || index.eventLeafCount(evId) <= 0) {
                System.out.printf(Locale.ROOT, "NOTE_BLOCK %-38s MISSING%n", evKey);
                continue;
            }
            int leaf = index.eventFirstLeaf(evId);
            int w = index.leafWaveId(leaf);
            float leafPitch = index.leafPitchMultiplier(leaf);
            int off = index.pitchInvariantOffset(w);
            float flat = EsdxFormat.dequantizeUnit(inv[off]);
            float hnr = EsdxFormat.dequantizeUnit(inv[off + 1]);
            float f0Conf = EsdxFormat.dequantizeUnit(inv[off + 5]);
            double f0Hz = index.descLogF0(w) > 0.0f ? Math.pow(2.0d, index.descLogF0(w)) : 0.0d;
            double effF0Hz = f0Hz * leafPitch;
            double centHz = Math.pow(2.0d, index.descLogCentroid(w));
            double nearestFSharp = nearestFSharpHz(effF0Hz > 0.0d ? effF0Hz : centHz * leafPitch);
            double centsErr = effF0Hz > 0.0d
                    ? Math.abs(1200.0d * (Math.log(effF0Hz / nearestFSharp) / Math.log(2.0d)))
                    : Double.NaN;
            System.out.printf(Locale.ROOT,
                    "NOTE_BLOCK %-38s wave=%4d dur=%4.0fms lp=%.2f flat=%.3f hnr=%.3f f0Conf=%.3f f0=%7.2fHz effF0=%7.2fHz cent=%7.2fHz target=%.2fHz err=%5.1fc%n",
                    evKey, w, index.waveDurationMillis(w), leafPitch, flat, hnr, f0Conf, f0Hz, effF0Hz, centHz, nearestFSharp, centsErr);
            if (f0Conf >= 0.35f && effF0Hz > 0.0d) {
                pitchedChecked++;
                if (centsErr <= 25.0d) {
                    tightFSharpMatches++;
                }
                // Pure harmonic melodic note-block instruments (chime has a dominant B7 metallic bar overtone at 3952 Hz)
                boolean isHarmonicMelodic = !evKey.endsWith(".chime") && !evKey.endsWith(".basedrum")
                        && !evKey.endsWith(".snare") && !evKey.endsWith(".hat");
                if (isHarmonicMelodic) {
                    assertTrue(centsErr <= 25.0d,
                            evKey + " F0=" + effF0Hz + "Hz deviated by " + centsErr + "c from F# (" + nearestFSharp + "Hz)");
                }
            }
        }
        System.out.printf(Locale.ROOT, "NOTE_BLOCK_SUMMARY pitchedChecked=%d tightFSharpMatches=%d%n",
                pitchedChecked, tightFSharpMatches);
        assertTrue(pitchedChecked >= 10, "Expected >=10 high-confidence pitched note_block instruments, got " + pitchedChecked);
        assertTrue(tightFSharpMatches >= 10, "Expected >=10 note_block instruments within 25c of F#, got " + tightFSharpMatches);

        AtomicLong clock = new AtomicLong(1_000L);
        SfxConfig cfg = SfxConfig.builder().subtitlePenalty(0.15f).build();
        try (InputStream eswbIn = Files.newInputStream(paths.eswb());
             WaveBankStore store = new WaveBankStore(
                     index,
                     tempDir.resolve("real-1.21.11-bank"),
                     eswbIn,
                     false,
                     WaveBankStore.FetchMode.LAZY,
                     WaveBankStore.DEFAULT_CDN_BASE_URL,
                     WaveBankStore.DEFAULT_L1_BYTES,
                     WaveBankStore.DEFAULT_L2_BYTES,
                     60_000L,
                     null,
                     clock::get,
                     Logger.getLogger("RealVanillaVal")
             )) {
            assertTrue(store.isBankComplete(), "Bundled real 1.21.11 bank must be complete");

            // (c) Self-match identity check on 5 decoded vanilla waves
            List<String> selfMatchKeys = List.of(
                    "minecraft:block.note_block.harp",
                    "minecraft:block.note_block.bass",
                    "minecraft:block.note_block.chime",
                    "minecraft:block.note_block.flute",
                    "minecraft:block.note_block.snare"
            );
            for (String key : selfMatchKeys) {
                int evId = index.findEvent(key);
                assertTrue(evId >= 0 && index.eventLeafCount(evId) > 0, "Missing self-match event " + key);
                int leaf = index.eventFirstLeaf(evId);
                int waveId = index.leafWaveId(leaf);
                ClientDecodedWave decoded = store.getOrDecodeWave(waveId, () -> false);
                assertNotNull(decoded, "Failed decoding vanilla wave for " + key);
                float[] pcm24k = ClientSoundMirror.resample(
                        decoded, 1.0f, SR, ClientSoundMirror.ResampleMode.KAISER_SINC);
                CompiledSfx compiled = DictionarySfxCompiler.compile(
                        SfxId.shared("self_" + key.substring(key.lastIndexOf('.') + 1)),
                        new PcmAudio(pcm24k, SR), "self-" + key, cfg, index, store, () -> false);
                assertTrue(compiled.voiceCount() >= 1, "Self-match emitted 0 voices for " + key);
                float[] rendered = DictionaryPerceptualArtifactWriter.renderViaMirror(compiled, index, store, false);
                boolean matchedOwnWave = false;
                for (int v = 0; v < compiled.voiceCount(); v++) {
                    if (index.leafWaveId(compiled.variantId(v)) == waveId) {
                        matchedOwnWave = true;
                        break;
                    }
                }
                double rmsOrig = rms(pcm24k);
                double rmsComp = rms(rendered);
                System.out.printf(Locale.ROOT,
                        "SELF_MATCH %-34s voices=%2d ownWave=%-5s firstKey=%-36s pitch=%.3f vol=%.3f rms=%.4f/%.4f%n",
                        key, compiled.voiceCount(), matchedOwnWave, compiled.soundKey(0),
                        compiled.pitch(0), compiled.volume(0), rmsOrig, rmsComp);
                assertTrue(matchedOwnWave, "Self-match did not select own wave for " + key);
                assertTrue(rmsComp > 0.005d, "Self-match rendered silence for " + key);
            }
        }
    }

    @Test
    void compilesCorpusAndSoundtrackAgainstRealVanillaBank() throws Exception {
        Assumptions.assumeFalse(System.getProperty(DictionaryPerceptualArtifactWriter.ITERATION_PROPERTY, "").isBlank(),
                "Takes minutes; name an iteration with -D" + DictionaryPerceptualArtifactWriter.ITERATION_PROPERTY + " to run it");
        CookedPaths paths = locateCooked12111();
        Assumptions.assumeTrue(paths != null,
                "Local cooked 1.21.11 vanilla.esdx + vanilla.eswb not present; skipping real-vanilla corpus");
        EsdxIndex index = EsdxReader.read(paths.esdx());
        // The default 30 s limit would silently cut the soundtrack
        SfxConfig cfg = SfxConfig.builder().subtitlePenalty(0.15f).maxDurationMillis(60_000L).build();
        SfxSoundtrack.Score score = SfxSoundtrack.loadScore();
        List<SfxFixtureCorpus.Clip> clips = new ArrayList<>(SfxFixtureCorpus.clips());
        clips.add(new SfxFixtureCorpus.Clip(SfxSoundtrack.NAME, SfxFixtureCorpus.Group.INSTRUMENT, "soundtrack",
                new double[0], SfxSoundtrack.render(score)));

        try (InputStream eswbIn = Files.newInputStream(paths.eswb());
             WaveBankStore store = new WaveBankStore(index, tempDir.resolve("real-corpus-bank"), eswbIn, false,
                     WaveBankStore.FetchMode.LAZY, WaveBankStore.DEFAULT_CDN_BASE_URL, WaveBankStore.DEFAULT_L1_BYTES,
                     WaveBankStore.DEFAULT_L2_BYTES, 60_000L, null, () -> 1_000L, Logger.getLogger("RealVanillaCorpus"))) {
            assertEquals(Set.of(), runCorpus("vanilla-1_21_11-full", clips, score, cfg, index, store, true),
                    "Clips that compile to no sound changed");
            // Known engine gap: without decoded audio, plain high sustained tones currently compile to nothing
            assertEquals(Set.of("flute_g5", "ocarina_a5", "oboe_a4"),
                    runCorpus("vanilla-1_21_11-desc", clips, score, cfg, index, store, false),
                    "Clips that compile to no sound changed");
        }
    }

    /** Compiles, renders and reports every clip, returning the names of those that produced no voices. */
    private static Set<String> runCorpus(String run, List<SfxFixtureCorpus.Clip> clips, SfxSoundtrack.Score score, SfxConfig cfg,
                                         EsdxIndex index, WaveBankStore store, boolean decodedAudio) throws Exception {
        Path root = DictionaryPerceptualArtifactWriter.resolveOutputRoot(run);
        // Compile one clip at a time so latency is not distorted by other work, then render in parallel
        CompiledSfx[] compiled = new CompiledSfx[clips.size()];
        double[] millis = new double[clips.size()];
        for (int i = 0; i < compiled.length; i++) {
            SfxFixtureCorpus.Clip clip = clips.get(i);
            long start = System.nanoTime();
            compiled[i] = DictionarySfxCompiler.compile(SfxId.shared(clip.name()), clip.audio(),
                    run + "-" + clip.name(), cfg, index, decodedAudio ? store : null, () -> false);
            millis[i] = (System.nanoTime() - start) / 1_000_000.0d;
            assertTrue(compiled[i].isDictionaryBacked(), clip.name());
            assertEquals(decodedAudio, compiled[i].bankComplete(), clip.name());
        }
        List<SfxCorpusReport.Row> rows = IntStream.range(0, compiled.length).parallel().mapToObj(i -> {
            SfxFixtureCorpus.Clip clip = clips.get(i);
            float[] source = PcmNormalizer.toCanonical(clip.audio(), () -> false).samples();
            float[] rendered = DictionaryPerceptualArtifactWriter.renderViaMirror(compiled[i], index, store, false);
            if (clip.name().equals(SfxSoundtrack.NAME)) {
                printSections(run, score, source, rendered, compiled[i], millis[i]);
            }
            try {
                return SfxCorpusReport.row(clip.name(), clip.group().name(), clip.family(), clip.notesHz(), source,
                        rendered, compiled[i], index, DictionaryPerceptualArtifactWriter.writeArtifacts(
                                root, clip.name(), source, rendered, compiled[i], index), millis[i]);
            } catch (IOException ex) {
                throw new UncheckedIOException(ex);
            }
        }).toList();
        SfxCorpusReport report = new SfxCorpusReport();
        rows.forEach(report::add);
        double clipSeconds = rows.stream().filter(r -> !r.family().equals("soundtrack")).mapToDouble(SfxCorpusReport.Row::seconds).sum();
        double clipMillis = rows.stream().filter(r -> !r.family().equals("soundtrack")).mapToDouble(SfxCorpusReport.Row::compileMillis).sum();
        System.out.printf(Locale.ROOT, "CORPUS_RUN %s clips=%.1fs compile=%.0fms (%.1f ms/s)%n%s%n",
                run, clipSeconds, clipMillis, clipMillis / clipSeconds, report.write(root));
        return rows.stream().filter(r -> r.voices() == 0).map(SfxCorpusReport.Row::name).collect(Collectors.toSet());
    }

    private static void printSections(String run, SfxSoundtrack.Score score, float[] source, float[] rendered,
                                      CompiledSfx compiled, double millis) {
        StringBuilder out = new StringBuilder(String.format(Locale.ROOT,
                "SOUNDTRACK %s seconds=%.1f voices=%d compile=%.0fms (%.1f ms/s)%n",
                run, score.seconds(), compiled.voiceCount(), millis, millis / score.seconds()));
        for (SfxSoundtrack.Section s : score.sections()) {
            int voices = 0;
            int peak = 0;
            for (int t = (int) Math.round(s.fromSeconds() * 20.0d); t < Math.round(s.toSeconds() * 20.0d); t++) {
                int n = compiled.tickEnd(t) - compiled.tickStart(t);
                voices += n;
                peak = Math.max(peak, n);
            }
            out.append(String.format(Locale.ROOT, "SOUNDTRACK   %-10s voices/s=%.1f peak/tick=%d coverage=%.2f%n", s.name(),
                    voices / (s.toSeconds() - s.fromSeconds()), peak,
                    SfxCorpusReport.coverage(source, rendered, (int) (s.fromSeconds() * SR), (int) (s.toSeconds() * SR))));
        }
        System.out.print(out);
    }

    private static double nearestFSharpHz(double freqHz) {
        double best = F_SHARP_OCTAVES[0];
        double bestRatio = Double.POSITIVE_INFINITY;
        for (double target : F_SHARP_OCTAVES) {
            double err = Math.abs(Math.log(Math.max(1.0d, freqHz) / target));
            if (err < bestRatio) {
                bestRatio = err;
                best = target;
            }
        }
        return best;
    }

    private static double rms(float[] samples) {
        double sum = 0.0d;
        for (float s : samples) {
            sum += (double) s * s;
        }
        return Math.sqrt(sum / Math.max(1, samples.length));
    }
}
