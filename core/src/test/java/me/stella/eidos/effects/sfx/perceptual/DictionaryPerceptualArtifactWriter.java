package me.stella.eidos.effects.sfx.perceptual;

import me.stella.eidos.effects.sfx.codec.ClientDecodedWave;
import me.stella.eidos.effects.sfx.dictionary.ClientSoundMirror;
import me.stella.eidos.effects.sfx.dictionary.EsdxFormat;
import me.stella.eidos.effects.sfx.dictionary.EsdxIndex;
import me.stella.eidos.effects.sfx.dictionary.WaveBankStore;
import me.stella.eidos.effects.sfx.dsp.CompiledSfx;
import me.stella.eidos.effects.sfx.dsp.FastFourierTransform;
import me.stella.eidos.effects.sfx.dsp.SfxInstrument;
import org.jetbrains.annotations.Nullable;

import javax.imageio.ImageIO;
import java.awt.Color;
import java.awt.Font;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.stream.Stream;

/**
 * Renders dictionary-compiled {@link CompiledSfx} clips through {@link ClientSoundMirror} and exports
 * {@code original.wav}, {@code compiled.wav}, {@code spectrogram.png}, {@code metrics.json}, and
 * {@code events.json} per clip under the folder chosen by {@link #resolveOutputRoot}.
 */
public final class DictionaryPerceptualArtifactWriter {

    public static final String ITERATION_PROPERTY = "eidos.sfx.iteration";

    public static final int SAMPLE_RATE = ClientSoundMirror.DEFAULT_ANALYSIS_SAMPLE_RATE;
    private static final int STFT_SIZE = 1024;
    private static final int STFT_HOP = 240; // 10 ms
    private static final double MIN_FREQ_HZ = 40.0d;
    private static final double MAX_FREQ_HZ = 10_000.0d;
    private static final double[] HANN = FastFourierTransform.hannWindow(STFT_SIZE);

    private static final Color[] PALETTE_COLORS = {
            new Color(0x4E79A7),
            new Color(0x59A14F),
            new Color(0xF28E2B),
            new Color(0xE15759),
            new Color(0x76B7B2),
            new Color(0xEDC948),
            new Color(0xB07AA1),
            new Color(0xFF9DA7),
            new Color(0x9C755F)
    };

    private DictionaryPerceptualArtifactWriter() {
    }

    /**
     * Output folder for one corpus run: {@code sfx-dictionary/<run>} in the build directory of {@code core}
     * by default, or
     * {@code sfx_lab/iterations/<name>-<run>} when {@value #ITERATION_PROPERTY} names an iteration to keep.
     *
     * @throws IllegalStateException if that iteration has already been graded
     */
    public static Path resolveOutputRoot(String run) throws IOException {
        Path repo = Files.isDirectory(Path.of("core/src/test")) ? Path.of("") : Path.of("..");
        String iteration = System.getProperty(ITERATION_PROPERTY, "").trim();
        if (iteration.isEmpty()) {
            String buildDir = System.getProperty("eidos.build.dir");
            Path base = buildDir != null ? Path.of(buildDir) : repo.resolve("core/target");
            return base.resolve("sfx-dictionary").resolve(run);
        }
        Path root = repo.resolve("sfx_lab/iterations").resolve(iteration + "-" + run);
        if (Files.isDirectory(root)) {
            try (Stream<Path> files = Files.walk(root, 2)) {
                if (files.anyMatch(f -> f.getFileName().toString().endsWith("codex_grade.json"))) {
                    throw new IllegalStateException("Refusing to overwrite graded iteration " + root
                            + "; choose another -D" + ITERATION_PROPERTY);
                }
            }
        }
        return root;
    }

    /**
     * Resolves an emitted {@code (eventKey, seed)} pair through {@link EsdxIndex} and
     * {@link ClientSoundMirror.LegacyRandom} identically to the Minecraft client sound selector.
     */
    public static int resolveLeafViaMirror(EsdxIndex index, String eventKey, long seed) {
        int evId = index.findEvent(eventKey);
        if (evId < 0) {
            throw new IllegalStateException("Unknown eventKey in EsdxIndex: " + eventKey);
        }
        int firstLeaf = index.eventFirstLeaf(evId);
        int leafCount = index.eventLeafCount(evId);
        int totalWeight = index.eventTotalWeight(evId);
        if (leafCount <= 0 || totalWeight <= 0) {
            throw new IllegalStateException("Event has no selectable leaves: " + eventKey);
        }
        int choice = new ClientSoundMirror.LegacyRandom(seed).nextInt(totalWeight);
        int leafOffset = totalWeight == leafCount
                ? choice
                : Math.min(leafCount - 1, (choice * leafCount) / totalWeight);
        return firstLeaf + leafOffset;
    }

    public static float[] renderViaMirror(CompiledSfx compiled, EsdxIndex index, WaveBankStore store) {
        return renderViaMirror(compiled, index, store, true);
    }

    public static float[] renderViaMirror(CompiledSfx compiled,
                                          EsdxIndex index,
                                          WaveBankStore store,
                                          boolean strictFlatSeedCheck) {
        int maxEndSample = Math.max(SAMPLE_RATE / 4,
                (int) Math.ceil((compiled.durationMillis() * SAMPLE_RATE) / 1000.0d) + SAMPLE_RATE / 2);
        for (int t = 0; t < compiled.tickCount(); t++) {
            int startSample = (int) Math.round((t * CompiledSfx.TICK_MILLIS * SAMPLE_RATE) / 1000.0d);
            for (int v = compiled.tickStart(t); v < compiled.tickEnd(t); v++) {
                int durSamples = (int) Math.ceil((compiled.sourceDurationMillis(v) * SAMPLE_RATE) / 1000.0d);
                if (startSample + durSamples > maxEndSample) {
                    maxEndSample = startSample + durSamples;
                }
            }
        }
        double[] mix = new double[maxEndSample];
        ClientSoundMirror.GainModel gainModel = index.gainModel();

        for (int t = 0; t < compiled.tickCount(); t++) {
            int startSample = (int) Math.round((t * CompiledSfx.TICK_MILLIS * SAMPLE_RATE) / 1000.0d);
            for (int v = compiled.tickStart(t); v < compiled.tickEnd(t); v++) {
                int leafId;
                if (strictFlatSeedCheck) {
                    leafId = resolveLeafViaMirror(index, compiled.soundKey(v), compiled.seed(v));
                    if (leafId != compiled.variantId(v)) {
                        throw new AssertionError("Mirror seed resolution mismatch at voice " + v
                                + " (" + compiled.soundKey(v) + ", seed=" + compiled.seed(v) + "): resolved leaf "
                                + leafId + " != compiled.variantId=" + compiled.variantId(v));
                    }
                } else {
                    leafId = compiled.variantId(v);
                    int evId = index.findEvent(compiled.soundKey(v));
                    if (evId < 0 || leafId < 0 || leafId >= index.leafCount() || index.leafEventId(leafId) != evId) {
                        throw new AssertionError("Invalid compiled leaf " + leafId + " for event " + compiled.soundKey(v));
                    }
                    if (index.leafSeed(leafId) != compiled.seed(v) || index.leafSeedAttempt(leafId) < 0) {
                        throw new AssertionError("Seed mismatch for leaf " + leafId + " of " + compiled.soundKey(v));
                    }
                }
                int waveId = index.leafWaveId(leafId);
                ClientDecodedWave wave = store.getOrDecodeWave(waveId, () -> false);
                if (wave == null) {
                    continue;
                }
                float effPitch = ClientSoundMirror.effectivePitch(
                        compiled.pitch(v), index.leafPitchMultiplier(leafId));
                float gain = ClientSoundMirror.instanceGain(
                        compiled.volume(v) * index.leafVolumeMultiplier(leafId), 1.0f, gainModel);
                if (gain <= 0.0f) {
                    continue;
                }
                float[] resampled = ClientSoundMirror.resample(
                        wave, effPitch, SAMPLE_RATE, ClientSoundMirror.ResampleMode.KAISER_SINC);
                int end = Math.min(mix.length, startSample + resampled.length);
                for (int i = startSample; i < end; i++) {
                    mix[i] += resampled[i - startSample] * gain;
                }
            }
        }

        float[] out = new float[maxEndSample];
        for (int i = 0; i < maxEndSample; i++) {
            out[i] = (float) mix[i];
        }
        ClientSoundMirror.applySoftLimiter(out);
        return out;
    }

    public static DictionaryMetrics writeArtifacts(Path iterRoot,
                                                   String fixtureName,
                                                   float[] originalCanonical,
                                                   float[] compiledAudio,
                                                   CompiledSfx compiled,
                                                   @Nullable EsdxIndex index) throws IOException {
        Path dir = iterRoot.resolve(fixtureName);
        Files.createDirectories(dir);

        OfflineMinecraftSfxRenderer.writeWav16(dir.resolve("original.wav"), originalCanonical, SAMPLE_RATE);
        OfflineMinecraftSfxRenderer.writeWav16(dir.resolve("compiled.wav"), compiledAudio, SAMPLE_RATE);

        int compareSamples = Math.max(originalCanonical.length,
                Math.min(compiledAudio.length, originalCanonical.length + SAMPLE_RATE / 2));
        double[][] origDb = computeLogSpectrogramDb(originalCanonical, compareSamples, 140);
        double[][] compDb = computeLogSpectrogramDb(compiledAudio, compareSamples, 140);

        writeComparisonPng(dir.resolve("spectrogram.png"), fixtureName, origDb, compDb, compareSamples, compiled);

        DictionaryMetrics metrics = computeMetrics(
                fixtureName, originalCanonical, compiledAudio, origDb, compDb, compiled, index);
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
                                           double[][] compDb,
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
        g.drawString("Eidos Dictionary OMP Comparison: " + fixtureName
                        + String.format(Locale.ROOT, "  (voices=%d, ticks=%d, bankComplete=%s)",
                        compiled.voiceCount(), compiled.tickCount(), compiled.bankComplete()),
                leftMargin, 22);

        int y0 = topMargin;
        drawSpectrogramPanel(g, leftMargin, y0, plotW, panelH, "1. Original Canonical PCM (24 kHz, dB)", origDb, false);
        int y1 = y0 + panelH + gap;
        drawSpectrogramPanel(g, leftMargin, y1, plotW, panelH, "2. ClientSoundMirror Dictionary Compiled (dB)", compDb, false);
        int y2 = y1 + panelH + gap;
        double[][] diff = new double[origDb.length][origDb[0].length];
        for (int f = 0; f < origDb.length; f++) {
            for (int r = 0; r < origDb[0].length; r++) {
                diff[f][r] = compDb[f][r] - origDb[f][r];
            }
        }
        drawSpectrogramPanel(g, leftMargin, y2, plotW, panelH, "3. Signed Spectral Difference (Compiled - Orig, dB)", diff, true);
        int y3 = y2 + panelH + gap;
        Map<String, Color> colorMap = drawPianoRollPanel(g, leftMargin, y3, plotW, panelH, totalSamples, compiled);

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

        int lx = leftMargin;
        int ly = y3 + panelH + 34;
        g.setFont(new Font(Font.SANS_SERIF, Font.PLAIN, 10));
        for (Map.Entry<String, Color> entry : colorMap.entrySet()) {
            String shortName = entry.getKey();
            int dot = shortName.lastIndexOf('.');
            if (dot >= 0) {
                shortName = shortName.substring(dot + 1);
            }
            if (lx + 90 > width - rightMargin) {
                break;
            }
            g.setColor(entry.getValue());
            g.fillRect(lx, ly - 9, 10, 10);
            g.setColor(new Color(0xD8DEE9));
            g.drawString(shortName, lx + 13, ly);
            lx += Math.max(66, shortName.length() * 7 + 22);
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
                tile.setRGB(px, py, signedDiff ? divergingRgb(val) : magmaRgb(val));
            }
        }
        g.drawImage(tile, x, y, null);
        drawFreqAxis(g, x, y, w, h);
    }

    private static Map<String, Color> drawPianoRollPanel(Graphics2D g,
                                                           int x,
                                                           int y,
                                                           int w,
                                                           int h,
                                                           int totalSamples,
                                                           CompiledSfx compiled) {
        g.setFont(new Font(Font.SANS_SERIF, Font.BOLD, 12));
        g.setColor(new Color(0xE5E9F0));
        g.drawString("4. Compiled Dictionary Events (Event Key + Effective Pitch + Gain)", x, y - 6);

        g.setColor(new Color(0x181B22));
        g.fillRect(x, y, w, h);
        drawFreqAxis(g, x, y, w, h);

        Map<String, Color> colors = new LinkedHashMap<>();
        double totalMs = Math.max(50.0d, (totalSamples * 1000.0d) / SAMPLE_RATE);
        for (int t = 0; t < compiled.tickCount(); t++) {
            double startMs = t * (double) CompiledSfx.TICK_MILLIS;
            int px = x + (int) Math.round((startMs / totalMs) * w);
            int pw = Math.max(4, (int) Math.round((CompiledSfx.TICK_MILLIS / totalMs) * w));
            for (int v = compiled.tickStart(t); v < compiled.tickEnd(t); v++) {
                String key = compiled.soundKey(v);
                Color base = colors.computeIfAbsent(key, ignored ->
                        PALETTE_COLORS[colors.size() % PALETTE_COLORS.length]);
                double freq = Math.max(MIN_FREQ_HZ, Math.min(MAX_FREQ_HZ, compiled.baseFreqHz(v)));
                double normY = Math.log(freq / MIN_FREQ_HZ) / Math.log(MAX_FREQ_HZ / MIN_FREQ_HZ);
                int py = y + h - 4 - (int) Math.round(normY * (h - 8));
                float effVol = Math.min(1.0f, compiled.volume(v) * compiled.soundVolumeMultiplier(v));
                int alpha = Math.max(90, Math.min(255, Math.round(effVol * 255.0f)));
                g.setColor(new Color(base.getRed(), base.getGreen(), base.getBlue(), alpha));
                g.fillRoundRect(px, py - 3, pw, 6, 3, 3);
            }
        }
        return colors;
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

    private static DictionaryMetrics computeMetrics(String fixtureName,
                                                    float[] orig,
                                                    float[] comp,
                                                    double[][] origDb,
                                                    double[][] compDb,
                                                    CompiledSfx compiled,
                                                    @Nullable EsdxIndex index) {
        double rmsOrig = rms(orig, orig.length);
        double rmsComp = rms(comp, Math.min(comp.length, orig.length));
        double centroidOrig = spectralCentroidHz(orig);
        double centroidComp = spectralCentroidHz(comp);
        double centroidRatio = centroidOrig > 1.0d ? centroidComp / centroidOrig : 1.0d;

        int frames = origDb.length;
        int rows = origDb[0].length;
        int activeFrames = Math.max(1, (orig.length + STFT_HOP - 1) / STFT_HOP);
        double sumSqActive = 0.0d, sumSqPost = 0.0d;
        int activeBins = 0, postBins = 0;
        double sumX = 0.0d, sumY = 0.0d, sumXX = 0.0d, sumYY = 0.0d, sumXY = 0.0d;
        for (int f = 0; f < frames; f++) {
            for (int r = 0; r < rows; r++) {
                double a = origDb[f][r];
                double b = compDb[f][r];
                if (a > -72.0d || b > -72.0d) {
                    double d = a - b;
                    if (f < activeFrames) {
                        sumSqActive += d * d;
                        activeBins++;
                    } else {
                        sumSqPost += d * d;
                        postBins++;
                    }
                }
                sumX += a;
                sumY += b;
                sumXX += a * a;
                sumYY += b * b;
                sumXY += a * b;
            }
        }
        int totalBins = frames * rows;
        int allBins = activeBins + postBins;
        double lsd = allBins > 0 ? Math.sqrt((sumSqActive + sumSqPost) / allBins) : 0.0d;
        double activeLsd = activeBins > 0 ? Math.sqrt(sumSqActive / activeBins) : 0.0d;
        double postLsd = postBins > 0 ? Math.sqrt(sumSqPost / postBins) : 0.0d;
        double cov = totalBins * sumXY - sumX * sumY;
        // A silent render has a constant spectrogram: its variance is rounding noise, not a signal to correlate with
        double varX = totalBins * sumXX - sumX * sumX;
        double varY = totalBins * sumYY - sumY * sumY;
        boolean flat = varX <= 1e-9d * totalBins * sumXX || varY <= 1e-9d * totalBins * sumYY;
        double corr = flat ? 0.0d : cov / Math.sqrt(varX * varY);

        double totalCompEnergy = 0.0d;
        double postCompEnergy = 0.0d;
        for (int i = 0; i < comp.length; i++) {
            double e = (double) comp[i] * comp[i];
            totalCompEnergy += e;
            if (i >= orig.length) {
                postCompEnergy += e;
            }
        }
        double tailEnergyRatio = totalCompEnergy > 1e-12d ? postCompEnergy / totalCompEnergy : 0.0d;

        double chromaSim = cosineSimilarity(chromaVector(orig), chromaVector(comp));

        Map<String, Integer> hist = new LinkedHashMap<>();
        double weightedFreqSum = 0.0d;
        double weightSum = 0.0d;
        for (int t = 0; t < compiled.tickCount(); t++) {
            for (int v = compiled.tickStart(t); v < compiled.tickEnd(t); v++) {
                hist.merge(compiled.soundKey(v), 1, Integer::sum);
                if (!isTonalVoice(compiled, v, index)) {
                    continue;
                }
                double f = compiled.baseFreqHz(v);
                double w = compiled.volume(v) * compiled.soundVolumeMultiplier(v);
                weightedFreqSum += f * w;
                weightSum += w;
            }
        }
        double dominantHz = weightSum > 1e-6d ? weightedFreqSum / weightSum : 0.0d;

        return new DictionaryMetrics(
                fixtureName,
                compiled.durationMillis(),
                compiled.tickCount(),
                compiled.voiceCount(),
                compiled.bankComplete(),
                compiled.loudnessOffsetDb(),
                compiled.peakVolume(),
                rmsOrig,
                rmsComp,
                centroidOrig,
                centroidComp,
                centroidRatio,
                lsd,
                activeLsd,
                postLsd,
                tailEnergyRatio,
                corr,
                chromaSim,
                dominantHz,
                hist
        );
    }

    public static boolean isTonalVoice(CompiledSfx compiled, int voiceIdx, @Nullable EsdxIndex index) {
        if (index != null) {
            int leafId = compiled.variantId(voiceIdx);
            if (leafId >= 0 && leafId < index.leafCount()) {
                int waveId = index.leafWaveId(leafId);
                byte[] inv = index.descPitchInvariantArray();
                int off = index.pitchInvariantOffset(waveId);
                float flatness = EsdxFormat.dequantizeUnit(inv[off]);
                float hnr = EsdxFormat.dequantizeUnit(inv[off + 1]);
                float f0Conf = EsdxFormat.dequantizeUnit(inv[off + 5]);
                return flatness < 0.20f && f0Conf >= 0.35f && hnr >= 0.30f;
            }
        }
        return compiled.brightness(voiceIdx) > 0.80f && compiled.instrument(voiceIdx).role() == SfxInstrument.Role.TONAL;
    }

    private static double rms(float[] samples, int limit) {
        int n = Math.min(samples.length, Math.max(0, limit));
        if (n == 0) {
            return 0.0d;
        }
        double sum = 0.0d;
        for (int i = 0; i < n; i++) {
            double s = samples[i];
            sum += s * s;
        }
        return Math.sqrt(sum / n);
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
        sb.append("  \"bankComplete\": ").append(compiled.bankComplete()).append(",\n");
        sb.append("  \"events\": [\n");
        boolean first = true;
        for (int t = 0; t < compiled.tickCount(); t++) {
            long ms = t * CompiledSfx.TICK_MILLIS;
            for (int v = compiled.tickStart(t); v < compiled.tickEnd(t); v++) {
                if (!first) {
                    sb.append(",\n");
                }
                first = false;
                float effPitch = ClientSoundMirror.effectivePitch(
                        compiled.pitch(v), compiled.soundPitchMultiplier(v));
                float effGain = ClientSoundMirror.instanceGain(
                        compiled.volume(v) * compiled.soundVolumeMultiplier(v),
                        1.0f,
                        ClientSoundMirror.GainModel.CLAMP_THEN_CATEGORY);
                sb.append(String.format(Locale.ROOT,
                        "    {\"tick\": %d, \"timeMs\": %d, \"soundKey\": \"%s\", \"variantId\": %d, "
                                + "\"seed\": %d, \"packetPitch\": %.4f, \"soundPitchMul\": %.4f, \"effectivePitch\": %.4f, "
                                + "\"packetVolume\": %.4f, \"soundVolumeMul\": %.4f, \"effectiveGain\": %.4f, "
                                + "\"attenuationDistance\": %d, \"sourceDurationMillis\": %d, \"baseFreqHz\": %.2f, \"salience\": %d}",
                        t, ms, compiled.soundKey(v), compiled.variantId(v), compiled.seed(v),
                        compiled.pitch(v), compiled.soundPitchMultiplier(v), effPitch,
                        compiled.volume(v), compiled.soundVolumeMultiplier(v), effGain,
                        compiled.attenuationDistance(v), compiled.sourceDurationMillis(v),
                        compiled.baseFreqHz(v), compiled.salience(v)));
            }
        }
        sb.append("\n  ]\n}\n");
        return sb.toString();
    }

    public record DictionaryMetrics(
            String fixture,
            long durationMillis,
            int tickCount,
            int voiceCount,
            boolean bankComplete,
            float loudnessOffsetDb,
            float peakVolume,
            double rmsOrig,
            double rmsCompiled,
            double spectralCentroidOrigHz,
            double spectralCentroidCompiledHz,
            double centroidRatio,
            double logSpectralDistanceDb,
            double activeLogSpectralDistanceDb,
            double postSourceLogSpectralDistanceDb,
            double tailEnergyRatio,
            double bandEnergyCorrelation,
            double chromaCosineSimilarity,
            double weightedFreqHz,
            Map<String, Integer> eventHistogram
    ) {
        public String toJson() {
            StringBuilder histJson = new StringBuilder("{");
            boolean first = true;
            for (Map.Entry<String, Integer> entry : eventHistogram.entrySet()) {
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
                      "bankComplete": %s,
                      "loudnessOffsetDb": %.2f,
                      "peakVolume": %.4f,
                      "rmsOrig": %.5f,
                      "rmsCompiled": %.5f,
                      "spectralCentroidOrigHz": %.2f,
                      "spectralCentroidCompiledHz": %.2f,
                      "centroidRatio": %.4f,
                      "logSpectralDistanceDb": %.2f,
                      "activeLogSpectralDistanceDb": %.2f,
                      "postSourceLogSpectralDistanceDb": %.2f,
                      "tailEnergyRatio": %.4f,
                      "bandEnergyCorrelation": %.4f,
                      "chromaCosineSimilarity": %.4f,
                      "weightedFreqHz": %.2f,
                      "eventHistogram": %s
                    }
                    """,
                    fixture, durationMillis, tickCount, voiceCount, bankComplete,
                    loudnessOffsetDb, peakVolume, rmsOrig, rmsCompiled,
                    spectralCentroidOrigHz, spectralCentroidCompiledHz, centroidRatio,
                    logSpectralDistanceDb, activeLogSpectralDistanceDb, postSourceLogSpectralDistanceDb,
                    tailEnergyRatio, bandEnergyCorrelation, chromaCosineSimilarity,
                    weightedFreqHz, histJson);
        }
    }
}
