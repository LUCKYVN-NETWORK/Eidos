package me.stella.eidos.effects.sfx.perceptual;

import me.stella.eidos.effects.sfx.dsp.FastFourierTransform;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

/** Checks that the evaluation clips are what they claim to be before anything is compiled against them. */
class SfxFixtureCorpusTest {

    private static final int SR = FixtureSynth.SR;

    @Test
    void corpusIsBalancedUniqueAndAudible() {
        List<SfxFixtureCorpus.Clip> clips = SfxFixtureCorpus.clips();
        assertEquals(144, clips.size());
        assertEquals(72, clips.stream().filter(c -> c.group() == SfxFixtureCorpus.Group.INSTRUMENT).count());
        assertEquals(13, SfxFixtureCorpus.byFamily().size());
        Set<String> names = new HashSet<>();
        Set<Integer> audio = new HashSet<>();
        for (SfxFixtureCorpus.Clip clip : clips) {
            float[] x = clip.audio().samples();
            assertTrue(names.add(clip.name()), "Duplicate clip name " + clip.name());
            assertTrue(audio.add(Arrays.hashCode(x)), "Duplicate audio in " + clip.name());
            assertTrue(clip.seconds() >= 0.2d && clip.seconds() <= 2.5d, clip.name() + " lasts " + clip.seconds() + "s");
            double peak = 0.0d;
            double sum = 0.0d;
            for (float v : x) {
                assertTrue(Float.isFinite(v), clip.name() + " has a non-finite sample");
                peak = Math.max(peak, Math.abs(v));
                sum += (double) v * v;
            }
            assertEquals(0.85d, peak, 1e-4d, clip.name() + " peak");
            assertTrue(Math.sqrt(sum / x.length) > 0.02d, clip.name() + " is nearly silent");
        }
    }

    @Test
    void synthesisIsDeterministic() {
        List<SfxFixtureCorpus.Clip> first = SfxFixtureCorpus.clips();
        List<SfxFixtureCorpus.Clip> second = SfxFixtureCorpus.synthesize();
        for (int i = 0; i < first.size(); i++) {
            assertArrayEquals(first.get(i).audio().samples(), second.get(i).audio().samples(), first.get(i).name());
        }
    }

    @Test
    void pitchedClipsContainTheirDeclaredNotes() {
        List<String> missing = new ArrayList<>();
        for (SfxFixtureCorpus.Clip clip : SfxFixtureCorpus.clips()) {
            if (!clip.pitched()) {
                continue;
            }
            double[] power = averagePower(clip.audio().samples());
            double max = Arrays.stream(power).max().orElseThrow();
            for (double hz : clip.notesHz()) {
                double best = 0.0d;
                for (int h = 1; h <= 4; h++) {
                    best = Math.max(best, peakNear(power, hz * h));
                }
                if (best < max * 1e-3d) {
                    missing.add(String.format("%s %.1fHz %.1fdB", clip.name(), hz, 10.0d * Math.log10(best / max)));
                }
            }
        }
        assertTrue(missing.isEmpty(), "Declared notes not audible: " + missing);
    }

    @Test
    void soundtrackIsALongSeamlessLoop() {
        SfxSoundtrack.Score score = SfxSoundtrack.loadScore();
        assertEquals(500, score.notes().size());
        assertEquals(40.0d, score.seconds(), 1e-9d);
        float[] x = SfxSoundtrack.render(score).samples();
        assertEquals(40 * SR, x.length);
        double largestStep = 0.0d;
        for (int i = 1; i < x.length; i++) {
            assertTrue(Float.isFinite(x[i]));
            largestStep = Math.max(largestStep, Math.abs(x[i] - x[i - 1]));
        }
        assertTrue(Math.abs(x[0] - x[x.length - 1]) <= largestStep, "Loop point clicks");
        for (SfxSoundtrack.Section section : score.sections()) {
            assertTrue(rms(x, section) > 0.01d, section.name() + " is nearly silent");
        }
        assertTrue(rms(x, score.sections().get(2)) > 1.5d * rms(x, score.sections().get(0)),
                "The battle section should be clearly louder than the opening");
    }

    private static double rms(float[] x, SfxSoundtrack.Section section) {
        int from = (int) (section.fromSeconds() * SR);
        int to = (int) (section.toSeconds() * SR);
        double sum = 0.0d;
        for (int i = from; i < to; i++) {
            sum += (double) x[i] * x[i];
        }
        return Math.sqrt(sum / (to - from));
    }

    private static double[] averagePower(float[] x) {
        int size = 8192;
        double[] hann = FastFourierTransform.hannWindow(size);
        double[] power = new double[size / 2];
        for (int start = 0; start == 0 || start + size / 2 < x.length; start += size / 4) {
            double[] re = new double[size];
            double[] im = new double[size];
            for (int i = 0; i < size && start + i < x.length; i++) {
                re[i] = x[start + i] * hann[i];
            }
            FastFourierTransform.fft(re, im);
            for (int k = 0; k < power.length; k++) {
                power[k] += re[k] * re[k] + im[k] * im[k];
            }
        }
        return power;
    }

    private static double peakNear(double[] power, double hz) {
        double bin = hz * power.length * 2.0d / SR;
        double best = 0.0d;
        for (int k = (int) Math.floor(bin * 0.985d); k <= Math.ceil(bin * 1.015d); k++) {
            if (k > 0 && k < power.length) {
                best = Math.max(best, power[k]);
            }
        }
        return best;
    }
}
