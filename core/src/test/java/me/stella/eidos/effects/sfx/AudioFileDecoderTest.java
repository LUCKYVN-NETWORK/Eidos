package me.stella.eidos.effects.sfx;

import me.stella.eidos.effects.sfx.codec.AudioFileDecoder;
import me.stella.eidos.effects.sfx.codec.PcmAudio;
import me.stella.eidos.effects.sfx.codec.PcmNormalizer;
import me.stella.eidos.effects.sfx.dsp.FastFourierTransform;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.CancellationException;

import static org.junit.jupiter.api.Assertions.*;

class AudioFileDecoderTest {

    @TempDir
    Path tempDir;

    private static byte[] loadFixtureBytes(String name) throws IOException {
        try (InputStream in = AudioFileDecoderTest.class.getResourceAsStream("/sfx/" + name)) {
            assertNotNull(in, "Missing test resource /sfx/" + name);
            return in.readAllBytes();
        }
    }

    private static double dominantFrequencyHz(PcmAudio audio) {
        int fftSize = 4096;
        double[] real = new double[fftSize];
        double[] imag = new double[fftSize];
        double[] win = FastFourierTransform.hannWindow(fftSize);
        int copy = Math.min(audio.samples().length, fftSize);
        for (int i = 0; i < copy; i++) {
            real[i] = audio.samples()[i] * win[i];
        }
        FastFourierTransform.fft(real, imag);
        int bestK = 1;
        double bestMag = -1.0d;
        for (int k = 1; k < fftSize / 2; k++) {
            double m = Math.hypot(real[k], imag[k]);
            if (m > bestMag) {
                bestMag = m;
                bestK = k;
            }
        }
        return bestK * ((double) audio.sampleRate() / fftSize);
    }

    @Test
    void decodesWavMp3AndOggVorbisFixturesAt440Hz() throws Exception {
        for (String ext : new String[]{"wav", "mp3", "ogg"}) {
            byte[] bytes = loadFixtureBytes("tone_440." + ext);
            PcmAudio decoded = AudioFileDecoder.decodeBytes(bytes, "tone_440." + ext, 5_000L, () -> false, null);
            assertTrue(decoded.samples().length > 4000, ext + " decoded too short");
            assertTrue(decoded.peakAmplitude() > 0.2f, ext + " peak too quiet");
            PcmAudio canonical = PcmNormalizer.toCanonical(decoded, () -> false);
            assertEquals(PcmNormalizer.CANONICAL_SAMPLE_RATE, canonical.sampleRate());
            double domHz = dominantFrequencyHz(canonical);
            assertEquals(440.0d, domHz, 12.0d, ext + " dominant freq mismatch: " + domHz);
        }
    }

    @Test
    void rejectsOggOpusPayloadWithClearIoException() throws Exception {
        byte[] opusBytes = loadFixtureBytes("unsupported_opus.ogg");
        IOException ex = assertThrows(IOException.class,
                () -> AudioFileDecoder.decodeBytes(opusBytes, "unsupported_opus.ogg", 5_000L, () -> false, null));
        String msg = ex.getMessage().toLowerCase();
        assertTrue(msg.contains("opus") || msg.contains("vorbis"), "Unexpected message: " + ex.getMessage());
    }

    @Test
    void detectsContainerByMagicBytesEvenWhenExtensionLies() throws Exception {
        byte[] oggBytes = loadFixtureBytes("tone_440.ogg");
        PcmAudio decoded = AudioFileDecoder.decodeBytes(oggBytes, "misleading.wav", 5_000L, () -> false, null);
        assertTrue(decoded.samples().length > 2000);

        byte[] wavBytes = loadFixtureBytes("tone_440.wav");
        PcmAudio decodedWav = AudioFileDecoder.decodeBytes(wavBytes, "misleading.ogg", 5_000L, () -> false, null);
        assertTrue(decodedWav.samples().length > 2000);
    }

    @Test
    void decodesWavBitDepthsFloatAndExtraRiffChunks() throws Exception {
        int sr = 24_000;
        int n = 480;
        float[] src = new float[n];
        for (int i = 0; i < n; i++) {
            src[i] = (float) (0.7d * Math.sin(2.0d * Math.PI * 300.0d * i / sr));
        }

        for (int bits : new int[]{8, 16, 24, 32}) {
            byte[] wav = buildWav(src, sr, 1, bits, false, true);
            PcmAudio pcm = AudioFileDecoder.decodeBytes(wav, "pcm_" + bits + ".wav", 5_000L, () -> false, null);
            assertEquals(n, pcm.samples().length);
            assertEquals(300.0d, dominantFrequencyHz(pcm), 15.0d);
        }

        byte[] floatWav = buildWav(src, sr, 3, 32, true, true);
        PcmAudio floatPcm = AudioFileDecoder.decodeBytes(floatWav, "float32.wav", 5_000L, () -> false, null);
        assertEquals(n, floatPcm.samples().length);
        assertTrue(floatPcm.peakAmplitude() > 0.6f);
    }

    @Test
    void antiPhaseStereoDownmixPreservesSignalAndDcBlockRemovesOffset() {
        int n = 2400;
        float[] left = new float[n];
        float[] right = new float[n];
        for (int i = 0; i < n; i++) {
            float s = (float) (0.6d * Math.sin(2.0d * Math.PI * 440.0d * i / 24_000.0d));
            left[i] = s;
            right[i] = -s;
        }
        float[] mono = PcmNormalizer.downmixStereo(left, right, n);
        double peak = 0.0d;
        for (float v : mono) {
            peak = Math.max(peak, Math.abs(v));
        }
        assertTrue(peak > 0.5d, "Anti-phase stereo cancelled out: peak=" + peak);

        // DC offset removal check
        float[] dcBiased = new float[4800];
        for (int i = 0; i < dcBiased.length; i++) {
            dcBiased[i] = 0.45f + 0.3f * (float) Math.sin(2.0d * Math.PI * 440.0d * i / 24_000.0d);
        }
        PcmAudio cleaned = PcmNormalizer.toCanonical(new PcmAudio(dcBiased, 24_000), () -> false);
        double tailMean = 0.0d;
        for (int i = 2400; i < cleaned.samples().length; i++) {
            tailMean += cleaned.samples()[i];
        }
        tailMean /= 2400.0d;
        assertTrue(Math.abs(tailMean) < 0.03d, "DC offset not removed: tailMean=" + tailMean);
    }

    @Test
    void enforcesMaxFileBytesMaxDurationAndCancellation() throws Exception {
        Path wavPath = tempDir.resolve("test.wav");
        Files.write(wavPath, loadFixtureBytes("tone_440.wav"));

        assertThrows(IOException.class,
                () -> AudioFileDecoder.decode(wavPath, 100L, 5_000L, () -> false, null));

        PcmAudio capped = AudioFileDecoder.decode(wavPath, 1024 * 1024L, 100L, () -> false, null);
        assertTrue(capped.durationMillis() <= 110L, "Duration cap exceeded: " + capped.durationMillis());

        assertThrows(CancellationException.class,
                () -> AudioFileDecoder.decode(wavPath, 1024 * 1024L, 5_000L, () -> true, null));

        assertThrows(IOException.class,
                () -> AudioFileDecoder.decodeBytes(new byte[]{1, 2, 3, 4}, "tiny.wav", 5_000L, () -> false, null));
    }

    private static byte[] buildWav(float[] samples, int sampleRate, int formatTag, int bitsPerSample,
                                   boolean extensible, boolean includeJunkChunk) {
        int bytesPerSample = bitsPerSample / 8;
        int dataSize = samples.length * bytesPerSample;
        int fmtSize = extensible ? 40 : 16;
        int junkTotal = includeJunkChunk ? 12 : 0;
        int totalSize = 12 + junkTotal + (8 + fmtSize) + (8 + dataSize);
        ByteBuffer buf = ByteBuffer.allocate(totalSize).order(ByteOrder.LITTLE_ENDIAN);
        buf.put(new byte[]{'R', 'I', 'F', 'F'});
        buf.putInt(totalSize - 8);
        buf.put(new byte[]{'W', 'A', 'V', 'E'});
        if (includeJunkChunk) {
            buf.put(new byte[]{'J', 'U', 'N', 'K'});
            buf.putInt(4);
            buf.putInt(0);
        }
        buf.put(new byte[]{'f', 'm', 't', ' '});
        buf.putInt(fmtSize);
        buf.putShort((short) (extensible ? 0xFFFE : formatTag));
        buf.putShort((short) 1);
        buf.putInt(sampleRate);
        buf.putInt(sampleRate * bytesPerSample);
        buf.putShort((short) bytesPerSample);
        buf.putShort((short) bitsPerSample);
        if (extensible) {
            buf.putShort((short) 22);
            buf.putShort((short) bitsPerSample);
            buf.putInt(4);
            buf.putShort((short) formatTag);
            for (int i = 0; i < 14; i++) {
                buf.put((byte) 0);
            }
        }
        buf.put(new byte[]{'d', 'a', 't', 'a'});
        buf.putInt(dataSize);
        for (float s : samples) {
            if (formatTag == 3) {
                buf.putFloat(s);
            } else if (bitsPerSample == 8) {
                buf.put((byte) Math.max(0, Math.min(255, Math.round(s * 127.0f + 128.0f))));
            } else if (bitsPerSample == 16) {
                buf.putShort((short) Math.round(s * 32767.0f));
            } else if (bitsPerSample == 24) {
                int v = Math.round(s * 8388607.0f);
                buf.put((byte) (v & 0xFF));
                buf.put((byte) ((v >> 8) & 0xFF));
                buf.put((byte) ((v >> 16) & 0xFF));
            } else if (bitsPerSample == 32) {
                buf.putInt((int) Math.round(s * 2147483647.0d));
            }
        }
        return buf.array();
    }
}
