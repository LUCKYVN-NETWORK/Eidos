package me.stella.eidos.effects.sfx.perceptual;

import me.stella.eidos.effects.sfx.dictionary.EsdxIndex;
import me.stella.eidos.effects.sfx.dsp.CompiledSfx;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Collects one row per evaluated clip and writes {@code summary.csv} plus a per-family {@code summary.md}.
 */
final class SfxCorpusReport {

    private static final int TICK = DictionaryPerceptualArtifactWriter.SAMPLE_RATE / 20;

    /**
     * @param coverage share of audible 50 ms source ticks whose rendered level is within 12 dB below the source
     * @param pitchErrorCents worst distance from a tonal voice to a harmonic of a declared note, or NaN
     * @param levelDb rendered minus source RMS over the source duration
     */
    record Row(String name, String group, String family, double seconds, int voices, double coverage, double levelDb,
               double activeLsdDb, double bandCorrelation, double chroma, double tailRatio, double centroidRatio,
               double pitchErrorCents, double compileMillis, String sounds) {
    }

    private final List<Row> rows = new ArrayList<>();

    static Row row(String name, String group, String family, double[] notesHz, float[] source, float[] rendered,
                   CompiledSfx compiled, EsdxIndex index, DictionaryPerceptualArtifactWriter.DictionaryMetrics m,
                   double compileMillis) {
        StringBuilder sounds = new StringBuilder();
        m.eventHistogram().entrySet().stream()
                .sorted(Map.Entry.<String, Integer>comparingByValue(Comparator.reverseOrder())
                        .thenComparing(Map.Entry.comparingByKey()))
                .forEach(e -> sounds.append(sounds.isEmpty() ? "" : " ").append(e.getKey()).append('x').append(e.getValue()));
        return new Row(name, group, family, source.length / (double) DictionaryPerceptualArtifactWriter.SAMPLE_RATE,
                compiled.voiceCount(), coverage(source, rendered, 0, source.length),
                20.0d * Math.log10(Math.max(1e-6d, m.rmsCompiled()) / Math.max(1e-6d, m.rmsOrig())),
                m.activeLogSpectralDistanceDb(), m.bandEnergyCorrelation(), m.chromaCosineSimilarity(),
                m.tailEnergyRatio(), m.centroidRatio(), pitchErrorCents(compiled, index, notesHz), compileMillis,
                sounds.toString());
    }

    static double coverage(float[] source, float[] rendered, int from, int to) {
        double peak = 0.0d;
        for (int s = from; s < to; s += TICK) {
            peak = Math.max(peak, tickRms(source, s, to));
        }
        int audible = 0;
        int covered = 0;
        for (int s = from; s < to; s += TICK) {
            double want = tickRms(source, s, to);
            if (want < peak * 0.0316d || want < 1e-4d) {
                continue;
            }
            audible++;
            if (tickRms(rendered, s, to) >= want * 0.25d) {
                covered++;
            }
        }
        return audible == 0 ? 1.0d : covered / (double) audible;
    }

    private static double tickRms(float[] x, int from, int limit) {
        int end = Math.min(from + TICK, limit);
        double sum = 0.0d;
        for (int i = from; i < Math.min(end, x.length); i++) {
            sum += (double) x[i] * x[i];
        }
        return Math.sqrt(sum / Math.max(1, end - from));
    }

    static double pitchErrorCents(CompiledSfx compiled, EsdxIndex index, double[] notesHz) {
        double worst = Double.NaN;
        for (int v = 0; v < compiled.voiceCount() && notesHz.length > 0; v++) {
            if (!DictionaryPerceptualArtifactWriter.isTonalVoice(compiled, v, index)) {
                continue;
            }
            double best = Double.POSITIVE_INFINITY;
            for (double note : notesHz) {
                for (int h = 1; h <= 6; h++) {
                    best = Math.min(best, Math.abs(1200.0d * Math.log(compiled.baseFreqHz(v) / (note * h)) / Math.log(2.0d)));
                }
            }
            worst = Double.isNaN(worst) ? best : Math.max(worst, best);
        }
        return worst;
    }

    synchronized void add(Row row) {
        rows.add(row);
    }

    List<Row> rows() {
        return List.copyOf(rows);
    }

    /** Writes both summaries and returns the Markdown text. */
    String write(Path root) throws IOException {
        Files.createDirectories(root);
        StringBuilder csv = new StringBuilder("name,group,family,seconds,voices,coverage,level_db,active_lsd_db,"
                + "band_corr,chroma,tail_ratio,centroid_ratio,pitch_error_cents,compile_ms,sounds\n");
        for (Row r : rows) {
            csv.append(String.format(Locale.ROOT, "%s,%s,%s,%.3f,%d,%.3f,%.2f,%.2f,%.4f,%.4f,%.4f,%.3f,%s,%.1f,%s%n",
                    r.name(), r.group(), r.family(), r.seconds(), r.voices(), r.coverage(), r.levelDb(), r.activeLsdDb(),
                    r.bandCorrelation(), r.chroma(), r.tailRatio(), r.centroidRatio(),
                    Double.isNaN(r.pitchErrorCents()) ? "" : String.format(Locale.ROOT, "%.1f", r.pitchErrorCents()),
                    r.compileMillis(), r.sounds()));
        }
        Files.writeString(root.resolve("summary.csv"), csv.toString().replace("\r\n", "\n"), StandardCharsets.UTF_8);

        Map<String, List<Row>> tables = new LinkedHashMap<>();
        for (Row r : rows) {
            tables.computeIfAbsent(r.family(), k -> new ArrayList<>()).add(r);
        }
        for (Row r : rows) {
            tables.computeIfAbsent("all " + r.group().toLowerCase(Locale.ROOT), k -> new ArrayList<>()).add(r);
        }
        tables.put("all clips", rows);
        StringBuilder md = new StringBuilder("| Family | Clips | Voices/s | Coverage | Level dB | Active LSD dB | Band corr "
                + "| Chroma | Tail | Zero-voice |\n|---|---:|---:|---:|---:|---:|---:|---:|---:|---:|\n");
        tables.forEach((name, list) -> md.append(String.format(Locale.ROOT,
                "| %s | %d | %.1f | %.2f | %.1f | %.1f | %.3f | %.3f | %.3f | %d |\n", name, list.size(),
                list.stream().mapToInt(Row::voices).sum() / list.stream().mapToDouble(Row::seconds).sum(),
                mean(list, Row::coverage), mean(list, Row::levelDb), mean(list, Row::activeLsdDb),
                mean(list, Row::bandCorrelation), mean(list, Row::chroma), mean(list, Row::tailRatio),
                list.stream().filter(r -> r.voices() == 0).count())));
        Files.writeString(root.resolve("summary.md"), md.toString(), StandardCharsets.UTF_8);
        return md.toString();
    }

    private static double mean(List<Row> list, java.util.function.ToDoubleFunction<Row> f) {
        return list.stream().mapToDouble(f).average().orElse(Double.NaN);
    }
}
