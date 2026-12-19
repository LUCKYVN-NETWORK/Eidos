package me.stella.eidos.effects.sfx.perceptual;

import me.stella.eidos.effects.sfx.SfxConfig;
import me.stella.eidos.effects.sfx.SfxId;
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
import java.io.UncheckedIOException;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.logging.Logger;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Compiles the instrument and combat corpus against the small synthetic bank, with and without decoded audio,
 * and exports per-clip artifacts plus a per-family summary.
 */
class DictionaryPerceptualCorpusTest {

    /** Clean mid-range notes the small bank can reach; every tonal voice must land on one of their harmonics. */
    private static final Set<String> EXACT_PITCH = Set.of(
            "piano_c4", "piano_high_c6", "piano_cmaj_chord", "electric_piano_a3", "organ_sustain_c4", "celesta_e6",
            "harp_c5", "flute_g5", "recorder_c5", "ocarina_a5", "clarinet_d4", "oboe_a4", "trumpet_c5",
            "glockenspiel_c7", "vibraphone_f4", "kalimba_a4", "coin_pickup", "cooldown_ready");

    @TempDir
    Path tempDir;

    private record Run(SfxCorpusReport report, Map<String, CompiledSfx> compiled,
                       Map<String, DictionaryPerceptualArtifactWriter.DictionaryMetrics> metrics) {
    }

    @Test
    void compilesWholeCorpusAgainstSyntheticBank() throws Exception {
        Run run = run("synthetic-full", true);
        // The small bank holds nothing like a triangle's inharmonic high partials
        assertOnlyTheseAreSilent(run, Set.of("triangle_ding"));
        assertVoicesAreWellFormed(run);
        assertMeans(run, "INSTRUMENT", 0.92d, 0.90d);
        assertMeans(run, "COMBAT", 0.86d, 0.80d);

        for (String kick : List.of("kick_acoustic", "kick_deep")) {
            assertFalse(run.metrics().get(kick).eventHistogram().containsKey("eidos:synth.snare"), kick + " used a snare");
        }
        for (String pure : List.of("flute_g5", "ocarina_a5")) {
            assertFalse(run.metrics().get(pure).eventHistogram().containsKey("eidos:synth.bit"), pure + " used the buzzy bit");
        }
        CompiledSfx chord = run.compiled().get("piano_cmaj_chord");
        long pitches = IntStream.range(chord.tickStart(0), chord.tickEnd(0))
                .mapToLong(v -> Math.round(chord.baseFreqHz(v))).distinct().count();
        assertTrue(pitches >= 3, "piano_cmaj_chord starts with only " + pitches + " distinct pitches");
        CompiledSfx charge = run.compiled().get("arcane_charge");
        assertTrue(IntStream.rangeClosed(0, 4).anyMatch(t -> charge.tickEnd(t) > charge.tickStart(t)),
                "arcane_charge stays silent for its first 250 ms");
    }

    @Test
    void compilesWholeCorpusFromDescriptorsAlone() throws Exception {
        Run run = run("synthetic-desc", false);
        // Known engine gap: without decoded audio, plain high flute-like tones currently compile to nothing
        assertOnlyTheseAreSilent(run, Set.of("triangle_ding", "flute_g5", "ocarina_a5"));
        assertVoicesAreWellFormed(run);
        assertMeans(run, "INSTRUMENT", 0.83d, 0.82d);
        assertMeans(run, "COMBAT", 0.86d, 0.75d);
    }

    private static void assertOnlyTheseAreSilent(Run run, Set<String> expected) {
        Set<String> silent = run.report().rows().stream()
                .filter(r -> r.voices() == 0).map(SfxCorpusReport.Row::name).collect(Collectors.toSet());
        assertEquals(expected, silent, "Clips that compile to no sound changed");
    }

    private static void assertMeans(Run run, String group, double minCoverage, double minChroma) {
        List<SfxCorpusReport.Row> rows = run.report().rows().stream().filter(r -> r.group().equals(group)).toList();
        double coverage = rows.stream().mapToDouble(SfxCorpusReport.Row::coverage).average().orElseThrow();
        double chroma = rows.stream().mapToDouble(SfxCorpusReport.Row::chroma).average().orElseThrow();
        assertTrue(coverage >= minCoverage, group + " mean coverage fell to " + coverage);
        assertTrue(chroma >= minChroma, group + " mean chroma similarity fell to " + chroma);
    }

    /** Rules every compiled clip must satisfy, whatever it sounds like. */
    private static void assertVoicesAreWellFormed(Run run) {
        for (SfxCorpusReport.Row row : run.report().rows()) {
            String name = row.name();
            CompiledSfx compiled = run.compiled().get(name);
            assertTrue(row.tailRatio() < 0.08d, name + " rings on after the source: " + row.tailRatio());
            if (EXACT_PITCH.contains(name) && row.voices() > 0) {
                assertTrue(row.pitchErrorCents() <= 25.0d, name + " is off pitch by " + row.pitchErrorCents() + " cents");
            }
            if (name.startsWith("hihat")) {
                assertEquals(0.0d, run.metrics().get(name).weightedFreqHz(), 1e-6d, name + " gained a tonal voice");
            }
            int lastKick = -100;
            for (int t = 0; t < compiled.tickCount(); t++) {
                int hats = 0;
                for (int v = compiled.tickStart(t); v < compiled.tickEnd(t); v++) {
                    switch (compiled.soundKey(v)) {
                        case "eidos:synth.hat" -> hats++;
                        case "eidos:synth.bit" -> {
                            float pitch = ClientSoundMirror.effectivePitch(compiled.pitch(v), compiled.soundPitchMultiplier(v));
                            assertEquals(440.0d * pitch, compiled.baseFreqHz(v), 8.8d * pitch, name + " bit fundamental");
                        }
                        case "eidos:synth.kick" -> {
                            if (name.startsWith("kick_")) {
                                assertTrue(t - lastKick >= 3, name + " retriggered its kick within 150 ms");
                            }
                            lastKick = t;
                        }
                        default -> {
                        }
                    }
                }
                assertTrue(hats <= 1, name + " stacked " + hats + " hats at tick " + t);
            }
        }
    }

    private Run run(String name, boolean decodedAudio) throws IOException {
        SyntheticDictionaryFixtures.DictionaryBundle bundle =
                SyntheticDictionaryFixtures.buildRichSyntheticDictionary("1.21.11");
        SfxConfig cfg = SfxConfig.builder().subtitlePenalty(0.15f).build();
        Path root = DictionaryPerceptualArtifactWriter.resolveOutputRoot(name);
        Map<String, CompiledSfx> compiledByName = new ConcurrentHashMap<>();
        Map<String, DictionaryPerceptualArtifactWriter.DictionaryMetrics> metricsByName = new ConcurrentHashMap<>();
        try (WaveBankStore store = new WaveBankStore(bundle.index(), tempDir.resolve(name),
                new ByteArrayInputStream(bundle.eswbBytes()), false, WaveBankStore.FetchMode.LAZY,
                WaveBankStore.DEFAULT_CDN_BASE_URL, WaveBankStore.DEFAULT_L1_BYTES, WaveBankStore.DEFAULT_L2_BYTES,
                60_000L, null, () -> 1_000L, Logger.getLogger("DictPerceptual"))) {
            List<SfxCorpusReport.Row> rows = SfxFixtureCorpus.clips().parallelStream().map(clip -> {
                CompiledSfx compiled = DictionarySfxCompiler.compile(SfxId.shared(clip.name()), clip.audio(),
                        "corpus-" + clip.name(), cfg, bundle.index(), decodedAudio ? store : null, () -> false);
                assertTrue(compiled.isDictionaryBacked(), clip.name());
                assertEquals(decodedAudio, compiled.bankComplete(), clip.name());
                float[] source = PcmNormalizer.toCanonical(clip.audio(), () -> false).samples();
                float[] rendered = DictionaryPerceptualArtifactWriter.renderViaMirror(compiled, bundle.index(), store);
                try {
                    var metrics = DictionaryPerceptualArtifactWriter.writeArtifacts(
                            root, clip.name(), source, rendered, compiled, bundle.index());
                    compiledByName.put(clip.name(), compiled);
                    metricsByName.put(clip.name(), metrics);
                    return SfxCorpusReport.row(clip.name(), clip.group().name(), clip.family(), clip.notesHz(), source,
                            rendered, compiled, bundle.index(), metrics, 0.0d);
                } catch (IOException ex) {
                    throw new UncheckedIOException(ex);
                }
            }).toList();
            SfxCorpusReport report = new SfxCorpusReport();
            rows.forEach(report::add);
            System.out.println(name + "\n" + report.write(root));
            return new Run(report, compiledByName, metricsByName);
        }
    }
}
