package me.stella.eidos.effects.sfx.perceptual;

import me.stella.eidos.effects.sfx.dsp.CompiledSfx;
import me.stella.eidos.effects.sfx.dsp.FastFourierTransform;
import me.stella.eidos.effects.sfx.dsp.SfxInstrument;

import javax.imageio.ImageIO;
import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Font;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;

/**
 * Generates aligned log-frequency spectrogram comparisons (original, proxy synthesis, signed difference,
 * and compiled voice piano roll) plus {@code metrics.json} and {@code events.json} in
 * {@code core/target/sfx-perceptual/<fixture>/}.
 */
public final class SpectrogramAndMetricsWriter {

    private static final int SAMPLE_RATE = OfflineMinecraftSfxRenderer.SAMPLE_RATE;
    private static final int STFT_SIZE = 1024;
    private static final int STFT_HOP = 240; // 10 ms
    private static final double MIN_FREQ_HZ = 40.0d;
    private static final double MAX_FREQ_HZ = 10_000.0d;
    private static final double[] HANN = FastFourierTransform.hannWindow(STFT_SIZE);

    private static final Map<String, Color> INSTRUMENT_COLORS = Map.of(
            "minecraft:block.note_block.bass", new Color(0x4E79A7),
            "minecraft:block.note_block.guitar", new Color(0x59A14F),
            "minecraft:block.note_block.harp", new Color(0xF28E2B),
            "minecraft:block.note_block.bit", new Color(0xE15759),
            "minecraft:block.note_block.flute", new Color(0x76B7B2),
            "minecraft:block.note_block.chime", new Color(0xEDC948),
            "minecraft:block.note_block.basedrum", new Color(0xB07AA1),
            "minecraft:block.note_block.snare", new Color(0xFF9DA7),
            "minecraft:block.note_block.hat", new Color(0xBAB0AC)
    );

    private SpectrogramAndMetricsWriter() {
    }

    public static Path resolvePerceptualOutputRoot() {
        Path repoCore = Path.of("core/src/test");
        if (Files.isDirectory(repoCore)) {
            return Path.of("core/target/sfx-perceptual");
        }
        return Path.of("target/sfx-perceptual");
    }

    public static Metrics writeArtifacts(String fixtureName,
                                         float[] originalCanonical,
                                         float[] synthesized,
                                         CompiledSfx compiled) throws IOException {
        Path dir = resolvePerceptualOutputRoot().resolve(fixtureName);
        Files.createDirectories(dir);

        OfflineMinecraftSfxRenderer.writeWav16(dir.resolve("original.wav"), originalCanonical, SAMPLE_RATE);
        OfflineMinecraftSfxRenderer.writeWav16(dir.resolve("synthesized.wav"), synthesized, SAMPLE_RATE);

        int compareSamples = Math.max(originalCanonical.length, Math.min(synthesized.length,
                originalCanonical.length + SAMPLE_RATE / 2));
        double[][] origDb = computeLogSpectrogramDb(originalCanonical, compareSamples, 140);
        double[][] synthDb = computeLogSpectrogramDb(synthesized, compareSamples, 140);

        writeComparisonPng(dir.resolve("spectrogram_comparison.png"), fixtureName,
                origDb, synthDb, compareSamples, compiled);

        Metrics metrics = computeMetrics(fixtureName, originalCanonical, synthesized, origDb, synthDb, compiled);
        Files.writeString(dir.resolve("metrics.json"), metrics.toJson(), StandardCharsets.UTF_8);
        Files.writeString(dir.resolve("events.json"), buildEventsJson(compiled), StandardCharsets.UTF_8);
        return metrics;
    }

    private static double[][] computeLogSpectrogramDb(float[] samples, int totalSamples, int freqRows) {
        int frames = Math.max(1, (totalSamples + STFT_HOP - 1) / STFT_HOP);
        double[][] grid = new double[frames][freqRows];
        double[] real = new double[STFT_SIZE];
        double[] imag = new double[STFT_SIZE];
        double[] mag = new double[STFT_SIZE / 2 + 1];
        double binHz = (double) SAMPLE_RATE / STFT_SIZE;
        double coh = STFT_SIZE * 0.5d;

        for (int f = 0; f < frames; f++) {
            int center = f * STFT_HOP + STFT_HOP / 2;
            int start = center - STFT_SIZE / 2;
            for (int i = 0; i < STFT_SIZE; i++) {
                int idx = start + i;
                real[i] = (idx >= 0 && idx < samples.length) ? samples[idx] * HANN[i] : 0.0d;
                imag[i] = 0.0d;
            }
            FastFourierTransform.fft(real, imag);
            for (int k = 0; k < mag.length; k++) {
                mag[k] = Math.hypot(real[k], imag[k]) / coh;
            }
            for (int r = 0; r < freqRows; r++) {
                double frac = (double) r / (freqRows - 1);
                double freq = MIN_FREQ_HZ * Math.pow(MAX_FREQ_HZ / MIN_FREQ_HZ, frac);
                double exactBin = freq / binHz;
                int b0 = Math.max(1, Math.min(mag.length - 2, (int) Math.floor(exactBin)));
                double t = Math.max(0.0d, Math.min(1.0d, exactBin - b0));
                double m = mag[b0] * (1.0d - t) + mag[b0 + 1] * t;
                grid[f][r] = Math.max(-90.0d, 20.0d * Math.log10(Math.max(m, 1e-5d)));
            }
        }
        return grid;
    }

    private static void writeComparisonPng(Path outPath,
                                           String fixtureName,
                                           double[][] origDb,
                                           double[][] synthDb,
                                           int totalSamples,
                                           CompiledSfx compiled) throws IOException {
        int plotW = 760;
        int panelH = 155;
        int leftMargin = 74;
        int rightMargin = 20;
        int topMargin = 38;
        int gap = 30;
        int width = leftMargin + plotW + rightMargin;
        int height = topMargin + 4 * panelH + 3 * gap + 56;

        BufferedImage img = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = img.createGraphics();
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        g.setColor(new Color(0x111318));
        g.fillRect(0, 0, width, height);

        g.setFont(new Font(Font.SANS_SERIF, Font.BOLD, 14));
        g.setColor(new Color(0xECEFF4));
        g.drawString("Eidos SFX Perceptual Comparison: " + fixtureName
                        + String.format(Locale.ROOT, "  (voices=%d, ticks=%d, ref=%.1f dBFS)",
                        compiled.voiceCount(), compiled.tickCount(), compiled.loudnessOffsetDb()),
                leftMargin, 22);

        int y0 = topMargin;
        drawSpectrogramPanel(g, leftMargin, y0, plotW, panelH, "1. Original Canonical PCM (24 kHz, dB)", origDb, false);
        int y1 = y0 + panelH + gap;
        drawSpectrogramPanel(g, leftMargin, y1, plotW, panelH, "2. Minecraft Proxy Synthesis (dB)", synthDb, false);
        int y2 = y1 + panelH + gap;
        double[][] diff = new double[origDb.length][origDb[0].length];
        for (int f = 0; f < origDb.length; f++) {
            for (int r = 0; r < origDb[0].length; r++) {
                diff[f][r] = synthDb[f][r] - origDb[f][r];
            }
        }
        drawSpectrogramPanel(g, leftMargin, y2, plotW, panelH, "3. Signed Spectral Difference (Synth - Orig, dB)", diff, true);
        int y3 = y2 + panelH + gap;
        drawPianoRollPanel(g, leftMargin, y3, plotW, panelH, totalSamples, compiled);

        // Time axis under bottom panel
        double totalMs = (totalSamples * 1000.0d) / SAMPLE_RATE;
        g.setFont(new Font(Font.SANS_SERIF, Font.PLAIN, 11));
        g.setColor(new Color(0xCBD5E1));
        int tickMarks = 6;
        for (int i = 0; i <= tickMarks; i++) {
            int x = leftMargin + (int) Math.round((plotW * (double) i) / tickMarks);
            int ms = (int) Math.round((totalMs * i) / tickMarks);
            g.drawLine(x, y3 + panelH, x, y3 + panelH + 4);
            g.drawString(ms + "ms", x - 14, y3 + panelH + 17);
        }

        // Instrument color legend
        int lx = leftMargin;
        int ly = y3 + panelH + 34;
        g.setFont(new Font(Font.SANS_SERIF, Font.PLAIN, 10));
        for (Map.Entry<String, Color> entry : INSTRUMENT_COLORS.entrySet()) {
            String shortName = entry.getKey().substring(entry.getKey().lastIndexOf('.') + 1);
            g.setColor(entry.getValue());
            g.fillRect(lx, ly - 9, 10, 10);
            g.setColor(new Color(0xD8DEE9));
            g.drawString(shortName, lx + 13, ly);
            lx += 68;
        }

        g.dispose();
        ImageIO.write(img, "png", outPath.toFile());
    }

    private static void drawSpectrogramPanel(Graphics2D g,
                                             int x,
                                             int y,
                                             int w,
                                             int h,
                                             String title,
                                             double[][] grid,
                                             boolean signedDiff) {
        g.setFont(new Font(Font.SANS_SERIF, Font.BOLD, 12));
        g.setColor(new Color(0xE5E9F0));
        g.drawString(title, x, y - 6);

        int frames = grid.length;
        int rows = grid[0].length;
        BufferedImage tile = new BufferedImage(w, h, BufferedImage.TYPE_INT_RGB);
        for (int px = 0; px < w; px++) {
            int f = Math.min(frames - 1, (int) ((px / (double) w) * frames));
            for (int py = 0; py < h; py++) {
                int r = Math.min(rows - 1, (int) (((h - 1 - py) / (double) h) * rows));
                double val = grid[f][r];
                int rgb = signedDiff ? divergingRgb(val) : magmaRgb(val);
                tile.setRGB(px, py, rgb);
            }
        }
        g.drawImage(tile, x, y, null);
        drawFreqAxis(g, x, y, w, h);
    }

    private static void drawPianoRollPanel(Graphics2D g,
                                           int x,
                                           int y,
                                           int w,
                                           int h,
                                           int totalSamples,
                                           CompiledSfx compiled) {
        g.setFont(new Font(Font.SANS_SERIF, Font.BOLD, 12));
        g.setColor(new Color(0xE5E9F0));
        g.drawString("4. Compiled Minecraft Events (Piano Roll + Percussive Lanes)", x, y - 6);

        g.setColor(new Color(0x181B22));
        g.fillRect(x, y, w, h);
        drawFreqAxis(g, x, y, w, h);

        double totalMs = Math.max(50.0d, (totalSamples * 1000.0d) / SAMPLE_RATE);
        for (int t = 0; t < compiled.tickCount(); t++) {
            double startMs = t * (double) CompiledSfx.TICK_MILLIS;
            int px = x + (int) Math.round((startMs / totalMs) * w);
            int pw = Math.max(4, (int) Math.round((CompiledSfx.TICK_MILLIS / totalMs) * w));
            int start = compiled.tickStart(t);
            int end = compiled.tickEnd(t);
            for (int v = start; v < end; v++) {
                SfxInstrument inst = compiled.instrument(v);
                double freq = inst.baseFrequencyHz() * compiled.pitch(v);
                double clampedFreq = Math.max(MIN_FREQ_HZ, Math.min(MAX_FREQ_HZ, freq));
                double normY = Math.log(clampedFreq / MIN_FREQ_HZ) / Math.log(MAX_FREQ_HZ / MIN_FREQ_HZ);
                int py = y + h - 4 - (int) Math.round(normY * (h - 8));
                Color base = INSTRUMENT_COLORS.getOrDefault(inst.soundKey(), Color.WHITE);
                int alpha = Math.max(85, Math.min(255, Math.round(compiled.volume(v) * 255.0f)));
                g.setColor(new Color(base.getRed(), base.getGreen(), base.getBlue(), alpha));
                int barH = inst.role() == SfxInstrument.Role.TONAL ? 6 : 8;
                g.fillRoundRect(px, py - barH / 2, pw, barH, 3, 3);
                if (inst.role() != SfxInstrument.Role.TONAL) {
                    g.setColor(Color.WHITE);
                    g.setStroke(new BasicStroke(1.0f));
                    g.drawRect(px, py - barH / 2, pw, barH);
                }
            }
        }
    }

    private static void drawFreqAxis(Graphics2D g, int x, int y, int w, int h) {
        g.setColor(new Color(0x3B4252));
        g.drawRect(x, y, w, h);
        double[] ticks = {55, 110, 220, 440, 880, 1760, 3520, 7040};
        g.setFont(new Font(Font.SANS_SERIF, Font.PLAIN, 10));
        for (double f : ticks) {
            double normY = Math.log(f / MIN_FREQ_HZ) / Math.log(MAX_FREQ_HZ / MIN_FREQ_HZ);
            int py = y + h - 1 - (int) Math.round(normY * (h - 1));
            g.setColor(new Color(255, 255, 255, 35));
            g.drawLine(x, py, x + w, py);
            g.setColor(new Color(0x94A3B8));
            g.drawString(((int) f) + "Hz", x - 44, py + 4);
        }
    }

    private static int magmaRgb(double db) {
        double t = Math.max(0.0d, Math.min(1.0d, (db + 84.0d) / 80.0d));
        int r, g, b;
        if (t < 0.35d) {
            double u = t / 0.35d;
            r = (int) (10 + u * 85);
            g = (int) (8 + u * 12);
            b = (int) (24 + u * 96);
        } else if (t < 0.72d) {
            double u = (t - 0.35d) / 0.37d;
            r = (int) (95 + u * 135);
            g = (int) (20 + u * 70);
            b = (int) (120 - u * 45);
        } else {
            double u = (t - 0.72d) / 0.28d;
            r = (int) (230 + u * 25);
            g = (int) (90 + u * 160);
            b = (int) (75 + u * 115);
        }
        return (clamp8(r) << 16) | (clamp8(g) << 8) | clamp8(b);
    }

    private static int divergingRgb(double diffDb) {
        double norm = Math.max(-1.0d, Math.min(1.0d, diffDb / 40.0d));
        if (norm >= 0.0d) {
            int r = (int) (18 + norm * 235);
            int g = (int) (20 + norm * 85);
            int b = (int) (26 * (1.0d - norm));
            return (clamp8(r) << 16) | (clamp8(g) << 8) | clamp8(b);
        } else {
            double u = -norm;
            int r = (int) (18 * (1.0d - u));
            int g = (int) (20 + u * 120);
            int b = (int) (26 + u * 225);
            return (clamp8(r) << 16) | (clamp8(g) << 8) | clamp8(b);
        }
    }

    private static int clamp8(int v) {
        return Math.max(0, Math.min(255, v));
    }

    private static Metrics computeMetrics(String fixtureName,
                                          float[] orig,
                                          float[] synth,
                                          double[][] origDb,
                                          double[][] synthDb,
                                          CompiledSfx compiled) {
        double rmsOrig = rms(orig);
        double rmsSynth = rms(synth);
        double centroidOrig = spectralCentroidHz(orig);
        double centroidSynth = spectralCentroidHz(synth);
        double centroidRatio = centroidOrig > 1.0d ? centroidSynth / centroidOrig : 1.0d;

        int frames = origDb.length;
        int rows = origDb[0].length;
        double sumSqDiff = 0.0d;
        int activeBins = 0;
        double sumX = 0.0d, sumY = 0.0d, sumXX = 0.0d, sumYY = 0.0d, sumXY = 0.0d;
        for (int f = 0; f < frames; f++) {
            for (int r = 0; r < rows; r++) {
                double a = origDb[f][r];
                double b = synthDb[f][r];
                if (a > -72.0d || b > -72.0d) {
                    double d = a - b;
                    sumSqDiff += d * d;
                    activeBins++;
                }
                sumX += a;
                sumY += b;
                sumXX += a * a;
                sumYY += b * b;
                sumXY += a * b;
            }
        }
        int totalBins = frames * rows;
        double lsd = activeBins > 0 ? Math.sqrt(sumSqDiff / activeBins) : 0.0d;
        double cov = totalBins * sumXY - sumX * sumY;
        double denom = Math.sqrt(Math.max(1e-12d, (totalBins * sumXX - sumX * sumX) * (totalBins * sumYY - sumY * sumY)));
        double corr = denom > 1e-9d ? cov / denom : 0.0d;

        double[] origChroma = chromaVector(orig);
        double[] synthChroma = chromaVector(synth);
        double chromaSim = cosineSimilarity(origChroma, synthChroma);

        // Count retrigger violations (< 150ms between same-instrument same-semitone triggers)
        Map<String, Long> lastTrigger = new HashMap<>();
        int retriggerViolations = 0;
        Map<String, Integer> hist = new LinkedHashMap<>();
        double weightedFreqSum = 0.0d;
        double weightSum = 0.0d;

        for (int t = 0; t < compiled.tickCount(); t++) {
            long ms = t * CompiledSfx.TICK_MILLIS;
            for (int v = compiled.tickStart(t); v < compiled.tickEnd(t); v++) {
                SfxInstrument inst = compiled.instrument(v);
                hist.merge(inst.soundKey(), 1, Integer::sum);
                if (inst.role() == SfxInstrument.Role.TONAL) {
                    double freq = inst.baseFrequencyHz() * compiled.pitch(v);
                    weightedFreqSum += freq * compiled.volume(v);
                    weightSum += compiled.volume(v);
                    long midi = Math.round(69.0d + 12.0d * (Math.log(freq / 440.0d) / Math.log(2.0d)));
                    String key = inst.index() + ":" + midi;
                    Long prev = lastTrigger.put(key, ms);
                    if (prev != null && (ms - prev) < 150L) {
                        retriggerViolations++;
                    }
                }
            }
        }
        double dominantHz = weightSum > 1e-6d ? weightedFreqSum / weightSum : 0.0d;

        return new Metrics(
                fixtureName,
                compiled.durationMillis(),
                compiled.tickCount(),
                compiled.voiceCount(),
                compiled.loudnessOffsetDb(),
                compiled.peakVolume(),
                rmsOrig,
                rmsSynth,
                centroidOrig,
                centroidSynth,
                centroidRatio,
                lsd,
                corr,
                chromaSim,
                dominantHz,
                retriggerViolations,
                hist
        );
    }

    private static double rms(float[] samples) {
        if (samples.length == 0) {
            return 0.0d;
        }
        double sum = 0.0d;
        for (float s : samples) {
            sum += (double) s * s;
        }
        return Math.sqrt(sum / samples.length);
    }

    private static double spectralCentroidHz(float[] samples) {
        if (samples.length == 0) {
            return 0.0d;
        }
        int fftSize = 2048;
        double[] win = FastFourierTransform.hannWindow(fftSize);
        double[] real = new double[fftSize];
        double[] imag = new double[fftSize];
        double[] magAccum = new double[fftSize / 2 + 1];
        int hops = Math.max(1, samples.length / 512);
        for (int h = 0; h < hops; h++) {
            int center = h * 512 + 256;
            int start = center - fftSize / 2;
            for (int i = 0; i < fftSize; i++) {
                int idx = start + i;
                real[i] = (idx >= 0 && idx < samples.length) ? samples[idx] * win[i] : 0.0d;
                imag[i] = 0.0d;
            }
            FastFourierTransform.fft(real, imag);
            for (int k = 1; k < magAccum.length; k++) {
                magAccum[k] += Math.hypot(real[k], imag[k]);
            }
        }
        double binHz = (double) SAMPLE_RATE / fftSize;
        double wSum = 0.0d;
        double eSum = 0.0d;
        for (int k = 1; k < magAccum.length; k++) {
            double e = magAccum[k];
            wSum += (k * binHz) * e;
            eSum += e;
        }
        return eSum > 1e-9d ? wSum / eSum : 0.0d;
    }

    private static double[] chromaVector(float[] samples) {
        double[] chroma = new double[12];
        if (samples.length == 0) {
            return chroma;
        }
        int fftSize = 2048;
        double[] win = FastFourierTransform.hannWindow(fftSize);
        double[] real = new double[fftSize];
        double[] imag = new double[fftSize];
        double binHz = (double) SAMPLE_RATE / fftSize;
        int hops = Math.max(1, samples.length / 480);
        for (int h = 0; h < hops; h++) {
            int center = h * 480 + 240;
            int start = center - fftSize / 2;
            for (int i = 0; i < fftSize; i++) {
                int idx = start + i;
                real[i] = (idx >= 0 && idx < samples.length) ? samples[idx] * win[i] : 0.0d;
                imag[i] = 0.0d;
            }
            FastFourierTransform.fft(real, imag);
            for (int k = 2; k < fftSize / 2; k++) {
                double f = k * binHz;
                if (f < 45.0d || f > 3200.0d) {
                    continue;
                }
                double m = Math.hypot(real[k], imag[k]);
                double midi = 69.0d + 12.0d * (Math.log(f / 440.0d) / Math.log(2.0d));
                int pc = Math.floorMod((int) Math.round(midi), 12);
                chroma[pc] += m * m;
            }
        }
        return chroma;
    }

    private static double cosineSimilarity(double[] a, double[] b) {
        double dot = 0.0d, na = 0.0d, nb = 0.0d;
        for (int i = 0; i < a.length; i++) {
            dot += a[i] * b[i];
            na += a[i] * a[i];
            nb += b[i] * b[i];
        }
        double d = Math.sqrt(na) * Math.sqrt(nb);
        return d > 1e-12d ? dot / d : 0.0d;
    }

    private static String buildEventsJson(CompiledSfx compiled) {
        StringBuilder sb = new StringBuilder();
        sb.append("{\n  \"id\": \"").append(compiled.id().value()).append("\",\n");
        sb.append("  \"durationMillis\": ").append(compiled.durationMillis()).append(",\n");
        sb.append("  \"tickCount\": ").append(compiled.tickCount()).append(",\n");
        sb.append("  \"voiceCount\": ").append(compiled.voiceCount()).append(",\n");
        sb.append("  \"events\": [\n");
        boolean first = true;
        for (int t = 0; t < compiled.tickCount(); t++) {
            long ms = t * CompiledSfx.TICK_MILLIS;
            for (int v = compiled.tickStart(t); v < compiled.tickEnd(t); v++) {
                if (!first) {
                    sb.append(",\n");
                }
                first = false;
                SfxInstrument inst = compiled.instrument(v);
                sb.append(String.format(Locale.ROOT,
                        "    {\"tick\": %d, \"timeMs\": %d, \"instrument\": \"%s\", \"role\": \"%s\", \"baseFreqHz\": %.2f, \"pitch\": %.4f, \"effectiveHz\": %.2f, \"volume\": %.4f, \"salience\": %d, \"brightness\": %.3f}",
                        t, ms, inst.soundKey(), inst.role().name(),
                        compiled.baseFreqHz(v), compiled.pitch(v),
                        inst.baseFrequencyHz() * compiled.pitch(v),
                        compiled.volume(v), compiled.salience(v), compiled.brightness(v)));
            }
        }
        sb.append("\n  ]\n}\n");
        return sb.toString();
    }

    public record Metrics(
            String fixture,
            long durationMillis,
            int tickCount,
            int voiceCount,
            float loudnessOffsetDb,
            float peakVolume,
            double rmsOrig,
            double rmsSynth,
            double spectralCentroidOrigHz,
            double spectralCentroidSynthHz,
            double centroidRatio,
            double logSpectralDistanceDb,
            double bandEnergyCorrelation,
            double chromaCosineSimilarity,
            double weightedTonalHz,
            int retriggerViolationsBelow150ms,
            Map<String, Integer> instrumentHistogram
    ) {
        public String toJson() {
            StringBuilder histJson = new StringBuilder("{");
            boolean first = true;
            for (Map.Entry<String, Integer> entry : instrumentHistogram.entrySet()) {
                if (!first) {
                    histJson.append(", ");
                }
                first = false;
                histJson.append("\"").append(entry.getKey()).append("\": ").append(entry.getValue());
            }
            histJson.append("}");
            return String.format(Locale.ROOT, """
                    {
                      "fixture": "%s",
                      "durationMillis": %d,
                      "tickCount": %d,
                      "voiceCount": %d,
                      "loudnessOffsetDb": %.2f,
                      "peakVolume": %.4f,
                      "rmsOrig": %.5f,
                      "rmsSynth": %.5f,
                      "spectralCentroidOrigHz": %.2f,
                      "spectralCentroidSynthHz": %.2f,
                      "centroidRatio": %.4f,
                      "logSpectralDistanceDb": %.2f,
                      "bandEnergyCorrelation": %.4f,
                      "chromaCosineSimilarity": %.4f,
                      "weightedTonalHz": %.2f,
                      "retriggerViolationsBelow150ms": %d,
                      "instrumentHistogram": %s
                    }
                    """,
                    fixture, durationMillis, tickCount, voiceCount, loudnessOffsetDb, peakVolume,
                    rmsOrig, rmsSynth, spectralCentroidOrigHz, spectralCentroidSynthHz, centroidRatio,
                    logSpectralDistanceDb, bandEnergyCorrelation, chromaCosineSimilarity,
                    weightedTonalHz, retriggerViolationsBelow150ms, histJson);
        }
    }
}
