package me.stella.eidos.effects.sfx;

import me.stella.eidos.effects.sfx.codec.PcmAudio;
import me.stella.eidos.effects.sfx.dsp.CompiledSfx;
import me.stella.eidos.effects.sfx.dsp.FastFourierTransform;
import me.stella.eidos.effects.sfx.dsp.FourierSfxCompiler;
import me.stella.eidos.effects.sfx.dsp.SfxInstrument;
import me.stella.eidos.effects.sfx.dsp.SfxInstrumentPalette;
import me.stella.eidos.effects.sound.SoundPriority;
import org.bukkit.SoundCategory;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;

import java.nio.file.Path;
import java.util.concurrent.CancellationException;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.*;

class FourierSfxCompilerTest {

    private static PcmAudio sine(double freqHz, double seconds, double amp) {
        int sr = 24_000;
        int n = (int) Math.round(sr * seconds);
        float[] samples = new float[n];
        for (int i = 0; i < n; i++) {
            samples[i] = (float) (amp * Math.sin(2.0d * Math.PI * freqHz * i / sr));
        }
        return new PcmAudio(samples, sr);
    }

    @Test
    void fftResolvesExactBinForPureComplexSine() {
        int n = 1024;
        double[] real = new double[n];
        double[] imag = new double[n];
        int bin = 37;
        for (int i = 0; i < n; i++) {
            double phase = (2.0d * Math.PI * bin * i) / n;
            real[i] = Math.cos(phase);
            imag[i] = Math.sin(phase);
        }
        FastFourierTransform.fft(real, imag);
        for (int k = 0; k < n; k++) {
            double mag = Math.hypot(real[k], imag[k]);
            if (k == bin) {
                assertEquals(n, mag, 1e-6d);
            } else {
                assertTrue(mag < 1e-6d, "Unexpected leakage at bin " + k + ": " + mag);
            }
        }
    }

    @Test
    void decimateRejectsNyquistAliasingAboveCutoff() {
        int sr = 24_000;
        int n = 4800;
        float[] highTone = new float[n];
        for (int i = 0; i < n; i++) {
            highTone[i] = (float) Math.sin(2.0d * Math.PI * 5_000.0d * i / sr);
        }
        float[] decimated = FastFourierTransform.decimate(highTone, 4);
        double peak = 0.0d;
        for (int i = 64; i < decimated.length - 64; i++) {
            peak = Math.max(peak, Math.abs(decimated[i]));
        }
        assertTrue(peak < 0.05d, "5 kHz tone aliased through 6 kHz decimation: peak=" + peak);
    }

    @Test
    void paletteCoversFullMultiOctaveRangeWithoutFlatClamping() {
        SfxInstrumentPalette palette = SfxInstrumentPalette.vanillaHybrid();
        double[] freqs = {55.0d, 110.0d, 220.0d, 440.0d, 880.0d, 1760.0d, 2637.0d};
        for (double f : freqs) {
            SfxInstrument inst = palette.selectTonal(f, 0.4f);
            assertNotNull(inst, "No instrument selected for " + f + " Hz");
            assertTrue(inst.supportsFrequency(f));
            float pitch = inst.pitchForFrequency(f);
            assertTrue(pitch >= 0.5f && pitch <= 2.0f);
            assertEquals(f, inst.baseFrequencyHz() * pitch, f * 0.01d);
        }
        assertNull(palette.selectTonal(20.0d, 0.5f));
        assertNull(palette.selectTonal(5000.0d, 0.5f));
    }

    @Test
    void silenceProducesEmptyCompiledSequence() {
        PcmAudio silence = new PcmAudio(new float[12_000], 24_000);
        CompiledSfx compiled = FourierSfxCompiler.compile(
                SfxId.shared("silence"), silence, "sha",
                SfxConfig.defaults(), SfxInstrumentPalette.vanillaHybrid(), () -> false);
        assertEquals(0, compiled.voiceCount());
        assertEquals(0, compiled.tickCount());
        assertTrue(compiled.toInfo().isEmpty());
    }

    @Test
    void compilationIsDeterministicAcrossRepeatedRuns() {
        PcmAudio pcm = sine(440.0d, 0.6d, 0.75d);
        SfxId id = SfxId.shared("determinism");
        SfxConfig cfg = SfxConfig.defaults();
        SfxInstrumentPalette palette = SfxInstrumentPalette.vanillaHybrid();

        CompiledSfx a = FourierSfxCompiler.compile(id, pcm, "abc", cfg, palette, () -> false);
        CompiledSfx b = FourierSfxCompiler.compile(id, pcm, "abc", cfg, palette, () -> false);

        assertEquals(a.tickCount(), b.tickCount());
        assertEquals(a.voiceCount(), b.voiceCount());
        assertTrue(a.voiceCount() >= 1);
        for (int i = 0; i < a.voiceCount(); i++) {
            assertEquals(a.instrument(i), b.instrument(i));
            assertEquals(a.pitch(i), b.pitch(i), 1e-6f);
            assertEquals(a.volume(i), b.volume(i), 1e-6f);
            assertEquals(a.seed(i), b.seed(i));
        }
    }

    @Test
    void quantizeToggleChangesMicrotonalPitchAndTransientZeroSuppressesPercussion() {
        PcmAudio offPitch = sine(453.0d, 0.4d, 0.8d); // between A4 (440) and A#4 (466.16)
        SfxConfig quantizedCfg = SfxConfig.builder().quantizeSemitones(true).build();
        SfxConfig unquantizedCfg = SfxConfig.builder().quantizeSemitones(false).build();
        SfxInstrumentPalette palette = SfxInstrumentPalette.vanillaHybrid();

        CompiledSfx q = FourierSfxCompiler.compile(SfxId.shared("q"), offPitch, "s1", quantizedCfg, palette, () -> false);
        CompiledSfx uq = FourierSfxCompiler.compile(SfxId.shared("uq"), offPitch, "s1", unquantizedCfg, palette, () -> false);
        assertTrue(q.voiceCount() >= 1 && uq.voiceCount() >= 1);
        double qHz = q.instrument(0).baseFrequencyHz() * q.pitch(0);
        double uqHz = uq.instrument(0).baseFrequencyHz() * uq.pitch(0);
        assertEquals(440.0d, qHz, 6.0d, "Quantized tone should snap to A4=440 Hz, got " + qHz);
        assertEquals(453.0d, uqHz, 6.0d, "Unquantized tone should preserve ~453 Hz, got " + uqHz);

        // Transient sensitivity 0 suppresses percussive events
        float[] burst = new float[6000];
        for (int i = 0; i < 600; i++) {
            burst[i] = (float) ((i % 2 == 0 ? 0.9d : -0.9d) * Math.exp(-i / 120.0d));
        }
        SfxConfig noPerc = SfxConfig.builder().transientSensitivity(0.0f).build();
        CompiledSfx noPercOut = FourierSfxCompiler.compile(
                SfxId.shared("noperc"), new PcmAudio(burst, 24_000), "s2", noPerc, palette, () -> false);
        for (int i = 0; i < noPercOut.voiceCount(); i++) {
            assertEquals(SfxInstrument.Role.TONAL, noPercOut.instrument(i).role());
        }
    }

    @Test
    void respectsCancellationAndMaxDurationCap() {
        PcmAudio longTone = sine(440.0d, 3.0d, 0.7d);
        AtomicBoolean cancelled = new AtomicBoolean(true);
        assertThrows(CancellationException.class, () -> FourierSfxCompiler.compile(
                SfxId.shared("cancel"), longTone, "sha",
                SfxConfig.defaults(), SfxInstrumentPalette.vanillaHybrid(), cancelled::get));

        SfxConfig shortCap = SfxConfig.builder().maxDurationMillis(500L).build();
        CompiledSfx capped = FourierSfxCompiler.compile(
                SfxId.shared("cap"), longTone, "sha",
                shortCap, SfxInstrumentPalette.vanillaHybrid(), () -> false);
        assertTrue(capped.durationMillis() <= 500L);
        assertTrue(capped.tickCount() <= 11);
    }

    @Test
    void sfxIdRequestAndConfigValidationAndYamlClamping() {
        assertEquals("eidos:combat/slash", SfxId.parse("Combat\\Slash.wav").value());
        assertEquals("my_plugin:boss/roar", SfxId.of("My Plugin", "Boss/Roar.ogg").value());
        assertEquals("myplugin:sub/hit",
                SfxId.fromRelativePath("myplugin", Path.of("sfx"), Path.of("sfx/sub/hit.mp3")).value());
        assertThrows(IllegalArgumentException.class, () -> SfxId.parse(" "));
        assertThrows(IllegalArgumentException.class, () -> SfxId.parse("a:b:c"));
        assertThrows(IllegalArgumentException.class, () -> SfxId.parse("../escape"));

        SfxRequest req = SfxRequest.of("laser")
                .withCategory(SoundCategory.PLAYERS)
                .withVolume(1.5f)
                .withPitchShift(30.0f)
                .withPriority(SoundPriority.CRITICAL);
        assertEquals(24.0f, req.pitchShiftSemitones());
        assertEquals(12.0f, SfxRequest.of("laser").withPitchScale(2.0f).pitchShiftSemitones(), 0.01f);
        assertThrows(IllegalArgumentException.class, () -> SfxRequest.of("laser", -1.0f));
        assertThrows(IllegalArgumentException.class, () -> SfxRequest.of("laser").withPitchScale(0.0f));

        YamlConfiguration yaml = new YamlConfiguration();
        yaml.set("effects.sfx.enabled", false);
        yaml.set("effects.sfx.max-active-playbacks", 999_999);
        yaml.set("effects.sfx.noise-floor-db", -120.0);
        yaml.set("effects.sfx.transient-sensitivity", 9.0);
        SfxConfig parsed = SfxConfig.fromYaml(yaml);
        assertFalse(parsed.enabled());
        assertEquals(4096, parsed.maxActivePlaybacks());
        assertEquals(-80.0f, parsed.noiseFloorDb());
        assertEquals(2.0f, parsed.transientSensitivity());
    }
}
