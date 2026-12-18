package me.stella.eidos.effects.sfx.dictionary;

import com.jcraft.jogg.Packet;
import com.jcraft.jogg.Page;
import com.jcraft.jogg.StreamState;
import com.jcraft.jogg.SyncState;
import com.jcraft.jorbis.Block;
import com.jcraft.jorbis.Comment;
import com.jcraft.jorbis.DspState;
import com.jcraft.jorbis.Info;
import me.stella.eidos.effects.sfx.codec.ClientDecodedWave;
import me.stella.eidos.effects.sfx.codec.OggVorbisDecoderSupport;
import me.stella.eidos.effects.sfx.dsp.FastFourierTransform;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.InputStream;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Tests {@link ClientSoundMirror} and {@link OggVorbisDecoderSupport#decodeClientNative} parity with
 * Minecraft client sound resolution, MC-98200 gain clamping, attenuation, JOrbis EOS/int16 decoding,
 * and pitch-coupled resampling.
 */
class ClientSoundMirrorTest {

    @Test
    void legacyRandomMatchesJavaUtilRandomAndSolvesNestedWeightedGraph() {
        long[] seeds = {0L, 1L, -1L, Long.MIN_VALUE, ClientSoundMirror.seedForAttempt(42)};
        for (long seed : seeds) {
            ClientSoundMirror.LegacyRandom mirror = new ClientSoundMirror.LegacyRandom(seed);
            Random jdk = new Random(seed);
            for (int bound : new int[]{1, 2, 3, 4, 7, 8, 13, 16, 37, 100}) {
                assertEquals(jdk.nextInt(bound), mirror.nextInt(bound), "nextInt(" + bound + ") mismatch for seed=" + seed);
            }
            for (int i = 0; i < 8; i++) {
                assertEquals(jdk.nextFloat(), mirror.nextFloat(), 0.0f, "nextFloat mismatch for seed=" + seed);
            }
        }

        // Synthetic sounds.json graph: flat weighted, nested type:"event" with MultipliedFloats, zero-weight, empty, cycle
        Map<String, ClientSoundMirror.SoundEventDef> graph = new LinkedHashMap<>();
        graph.put("eidos:inner_sub", new ClientSoundMirror.SoundEventDef(
                "eidos:inner_sub",
                List.of(
                        ClientSoundMirror.SoundEntry.file("eidos:sub_a", 0.5f, 1.25f, 3, 24, true),
                        ClientSoundMirror.SoundEntry.file("eidos:sub_zero", 1.0f, 1.0f, 0, 16, false),
                        ClientSoundMirror.SoundEntry.file("eidos:sub_b", 0.75f, 0.8f, 2, 32, false)
                )
        ));
        graph.put("eidos:root", new ClientSoundMirror.SoundEventDef(
                "eidos:root",
                List.of(
                        ClientSoundMirror.SoundEntry.file("eidos:direct_zero", 1.0f, 1.0f, 0, 16),
                        ClientSoundMirror.SoundEntry.file("eidos:direct_main", 0.9f, 1.1f, 4, 18),
                        ClientSoundMirror.SoundEntry.event("eidos:inner_sub", 0.6f, 0.8f, 99, false),
                        ClientSoundMirror.SoundEntry.file("eidos:direct_tail", 0.4f, 1.5f, 1, 40)
                )
        ));
        graph.put("eidos:empty_event", new ClientSoundMirror.SoundEventDef("eidos:empty_event", List.of()));
        graph.put("eidos:zero_only", new ClientSoundMirror.SoundEventDef(
                "eidos:zero_only",
                List.of(ClientSoundMirror.SoundEntry.file("eidos:dead", 1.0f, 1.0f, 0, 16))
        ));
        graph.put("eidos:cycle_a", new ClientSoundMirror.SoundEventDef(
                "eidos:cycle_a",
                List.of(ClientSoundMirror.SoundEntry.event("eidos:cycle_b", 1.0f, 1.0f, false))
        ));
        graph.put("eidos:cycle_b", new ClientSoundMirror.SoundEventDef(
                "eidos:cycle_b",
                List.of(ClientSoundMirror.SoundEntry.event("eidos:cycle_a", 1.0f, 1.0f, false))
        ));

        assertNull(ClientSoundMirror.resolve(graph, "eidos:empty_event", 123L));
        assertNull(ClientSoundMirror.resolve(graph, "eidos:zero_only", 123L));
        assertNull(ClientSoundMirror.resolve(graph, "eidos:cycle_a", 123L));
        assertNull(ClientSoundMirror.resolve(graph, "eidos:missing", 123L));
        assertEquals(-1, ClientSoundMirror.solveSeedAttempt(graph, "eidos:empty_event", 0, 100));
        assertEquals(-1, ClientSoundMirror.solveSeedAttempt(graph, "eidos:zero_only", 0, 100));

        List<ClientSoundMirror.ResolvedSound> leaves = ClientSoundMirror.flattenLeaves(graph, "eidos:root");
        assertEquals(6, leaves.size());

        // Verify zero-weight leaves cannot be solved
        assertEquals(-1, ClientSoundMirror.solveSeedAttempt(graph, "eidos:root", 0, 1000));
        assertEquals(-1, ClientSoundMirror.solveSeedAttempt(graph, "eidos:root", 3, 1000));
        assertThrows(IllegalArgumentException.class, () -> ClientSoundMirror.solveSeed(graph, "eidos:root", 0));

        // Verify every reachable leaf round-trips through solveSeed -> resolve with exact MultipliedFloats & OR'd stream
        int[] reachable = {1, 2, 4, 5};
        for (int idx : reachable) {
            long seed = ClientSoundMirror.solveSeed(graph, "eidos:root", idx);
            ClientSoundMirror.ResolvedSound resolved = ClientSoundMirror.resolve(graph, "eidos:root", seed);
            assertNotNull(resolved, "Resolved null for leaf " + idx);
            ClientSoundMirror.ResolvedSound expected = leaves.get(idx);
            assertEquals(idx, resolved.leafIndex());
            assertEquals(expected.soundPath(), resolved.soundPath());
            assertEquals(expected.volumeMultiplier(), resolved.volumeMultiplier(), 1e-6f);
            assertEquals(expected.pitchMultiplier(), resolved.pitchMultiplier(), 1e-6f);
            assertEquals(expected.attenuationDistance(), resolved.attenuationDistance());
            assertEquals(expected.stream(), resolved.stream());
        }

        // Check nested MultipliedFloats explicitly: sub_a = (0.5 * 0.6 = 0.30, 1.25 * 0.8 = 1.00, att=24, stream=true)
        ClientSoundMirror.ResolvedSound subA = ClientSoundMirror.resolve(
                graph, "eidos:root", ClientSoundMirror.solveSeed(graph, "eidos:root", 2));
        assertNotNull(subA);
        assertEquals(0.30f, subA.volumeMultiplier(), 1e-6f);
        assertEquals(1.00f, subA.pitchMultiplier(), 1e-6f);
        assertEquals(24, subA.attenuationDistance());
        assertTrue(subA.stream());

        // Check flat list solveSeed and zero-weight rejection
        List<ClientSoundMirror.SoundEntry> flat = List.of(
                ClientSoundMirror.SoundEntry.file("eidos:zero", 1.0f, 1.0f, 0, 16),
                ClientSoundMirror.SoundEntry.file("eidos:one", 1.0f, 1.0f, 1, 16),
                ClientSoundMirror.SoundEntry.file("eidos:seven", 1.0f, 1.0f, 7, 16)
        );
        assertThrows(IllegalArgumentException.class, () -> ClientSoundMirror.solveSeed(flat, 0));
        assertEquals("eidos:one", ClientSoundMirror.resolve(flat, ClientSoundMirror.solveSeed(flat, 1)).soundPath());
        assertEquals("eidos:seven", ClientSoundMirror.resolve(flat, ClientSoundMirror.solveSeed(flat, 2)).soundPath());
    }

    @Test
    void gainModelMc98200InversePitchAttenuationAndSoftLimiterParity() {
        assertEquals(ClientSoundMirror.GainModel.CLAMP_PRODUCT, ClientSoundMirror.GainModel.forMcVersion("1.21.4"));
        assertEquals(ClientSoundMirror.GainModel.CLAMP_PRODUCT, ClientSoundMirror.GainModel.forMcVersion("1.21.8"));
        assertEquals(ClientSoundMirror.GainModel.CLAMP_THEN_CATEGORY, ClientSoundMirror.GainModel.forMcVersion("1.21.9"));
        assertEquals(ClientSoundMirror.GainModel.CLAMP_THEN_CATEGORY, ClientSoundMirror.GainModel.forMcVersion("1.21.11"));

        // MC-98200: instanceVol=2.0, categoryVol=0.5 -> 1.0 on 1.21.4 vs 0.5 on 1.21.11
        assertEquals(1.0f, ClientSoundMirror.instanceGain(2.0f, 0.5f, ClientSoundMirror.GainModel.CLAMP_PRODUCT), 1e-6f);
        assertEquals(0.5f, ClientSoundMirror.instanceGain(2.0f, 0.5f, ClientSoundMirror.GainModel.CLAMP_THEN_CATEGORY), 1e-6f);
        assertEquals(0.4f, ClientSoundMirror.instanceGain(0.8f, 0.5f, ClientSoundMirror.GainModel.CLAMP_PRODUCT), 1e-6f);
        assertEquals(0.4f, ClientSoundMirror.instanceGain(0.8f, 0.5f, ClientSoundMirror.GainModel.CLAMP_THEN_CATEGORY), 1e-6f);

        // Inverse packet pitch solver: soundPitch=0.8, desired=1.8 -> packetPitch=2.25 -> effectivePitch=1.8
        float pktPitch = ClientSoundMirror.packetPitch(1.8f, 0.8f);
        assertEquals(2.25f, pktPitch, 1e-6f);
        assertEquals(1.8f, ClientSoundMirror.effectivePitch(pktPitch, 0.8f), 1e-6f);
        assertEquals(0.625f, ClientSoundMirror.packetPitch(0.2f, 0.8f), 1e-6f);
        assertEquals(2.5f, ClientSoundMirror.packetPitch(3.0f, 0.8f), 1e-6f);
        assertEquals(0.5f, ClientSoundMirror.effectivePitch(0.1f, 0.8f), 1e-6f);
        assertEquals(2.0f, ClientSoundMirror.effectivePitch(4.0f, 0.8f), 1e-6f);

        // Attenuation distances (3..48 and bell vol=12 -> 192 blocks)
        assertEquals(3.0f, ClientSoundMirror.maxDistance(1.0f, 3), 1e-6f);
        assertEquals(48.0f, ClientSoundMirror.maxDistance(1.0f, 48), 1e-6f);
        assertEquals(16.0f, ClientSoundMirror.maxDistance(0.25f, 16), 1e-6f);
        assertEquals(192.0f, ClientSoundMirror.maxDistance(12.0f, 16), 1e-6f);

        assertEquals(0.5f, ClientSoundMirror.linearAttenuationGain(
                12.0f, 0.5f, 16, 0.0d, ClientSoundMirror.GainModel.CLAMP_THEN_CATEGORY), 1e-6f);
        assertEquals(0.25f, ClientSoundMirror.linearAttenuationGain(
                12.0f, 0.5f, 16, 96.0d, ClientSoundMirror.GainModel.CLAMP_THEN_CATEGORY), 1e-6f);
        assertEquals(0.0f, ClientSoundMirror.linearAttenuationGain(
                12.0f, 0.5f, 16, 192.0d, ClientSoundMirror.GainModel.CLAMP_THEN_CATEGORY), 1e-6f);

        // Soft limiter above 0.9
        assertEquals(0.85f, ClientSoundMirror.softLimit(0.85f), 1e-6f);
        assertEquals(-0.85f, ClientSoundMirror.softLimit(-0.85f), 1e-6f);
        float limited = ClientSoundMirror.softLimit(1.5f);
        assertTrue(limited > 0.9f && limited < 1.0f, "Expected soft-limited peak in (0.9, 1.0), got " + limited);
        assertEquals(-limited, ClientSoundMirror.softLimit(-1.5f), 1e-6f);
    }

    @Test
    void eosGranuleposTrimAndClientInt16QuantizationParityOnTone440Ogg() throws Exception {
        byte[] oggBytes;
        try (InputStream in = ClientSoundMirrorTest.class.getResourceAsStream("/sfx/tone_440.ogg")) {
            assertNotNull(in, "Missing /sfx/tone_440.ogg");
            oggBytes = in.readAllBytes();
        }

        ClientDecodedWave decoded = OggVorbisDecoderSupport.decodeClientNative(oggBytes, () -> false);
        RawJOrbisResult raw = decodeRawJOrbisForParity(oggBytes);

        assertEquals(raw.sampleRate, decoded.sampleRate());
        assertEquals(raw.channels, decoded.channels());
        int expectedFrames = (raw.eosGranulePos > 0L && raw.eosGranulePos < raw.rawFloats.length)
                ? (int) raw.eosGranulePos
                : raw.rawFloats.length;
        assertEquals(expectedFrames, decoded.frameCount(), "EOS granulepos trim mismatch");
        assertEquals(expectedFrames, decoded.pcm16Mono().length);

        for (int i = 0; i < expectedFrames; i++) {
            int q = (int) (raw.rawFloats[i] * 32767.5f - 0.5f);
            short expected = (short) Math.max(-32768, Math.min(32767, q));
            assertEquals(expected, decoded.pcm16Mono()[i], "Sample " + i + " int16 quantization mismatch");
        }

        // Also confirm unsupported_opus.ogg fails cleanly
        try (InputStream opusIn = ClientSoundMirrorTest.class.getResourceAsStream("/sfx/unsupported_opus.ogg")) {
            assertNotNull(opusIn);
            byte[] opus = opusIn.readAllBytes();
            assertThrows(IOException.class, () -> OggVorbisDecoderSupport.decodeClientNative(opus, () -> false));
        }
    }

    @Test
    void resampleMirrorOneKhzAt48KhzRendersAccurateFrequencyAndDurationAtHalfAndDoublePitch() {
        int nativeSr = 48_000;
        int targetSr = 24_000;
        int n = 24_000; // 0.5 s at 48 kHz
        short[] pcm = new short[n];
        for (int i = 0; i < n; i++) {
            double s = 0.8d * Math.sin(2.0d * Math.PI * 1000.0d * i / nativeSr);
            pcm[i] = (short) Math.round(s * 32767.0d);
        }
        ClientDecodedWave wave = new ClientDecodedWave(pcm, nativeSr, 1, n);

        float[] pitches = {0.5f, 2.0f};
        double[] expectedHz = {500.0d, 2000.0d};
        ClientSoundMirror.ResampleMode[] modes = {
                ClientSoundMirror.ResampleMode.KAISER_SINC,
                ClientSoundMirror.ResampleMode.CUBIC
        };

        for (ClientSoundMirror.ResampleMode mode : modes) {
            for (int pIdx = 0; pIdx < pitches.length; pIdx++) {
                float p = pitches[pIdx];
                double expectedDurSec = ClientSoundMirror.playedDurationSeconds(n, nativeSr, p);
                assertEquals((double) n / (nativeSr * p), expectedDurSec, 1e-9d);
                int expectedOutSamples = (int) Math.round(expectedDurSec * targetSr);

                float[] resampled = ClientSoundMirror.resample(wave, p, targetSr, mode);
                assertTrue(Math.abs(resampled.length - expectedOutSamples) <= 1,
                        mode + " pitch=" + p + " length=" + resampled.length + " expected=" + expectedOutSamples);

                int fftSize = 4096;
                double binHz = (double) targetSr / fftSize;
                int offset = Math.min(2048, Math.max(0, (resampled.length - fftSize) / 2));
                int peakBin = dominantBin(resampled, offset, fftSize);
                double peakHz = peakBin * binHz;
                int expectedBin = (int) Math.round(expectedHz[pIdx] / binHz);
                assertTrue(Math.abs(peakBin - expectedBin) <= 1,
                        mode + " pitch=" + p + " peakBin=" + peakBin + " (" + peakHz + " Hz), expectedBin="
                                + expectedBin + " (" + expectedHz[pIdx] + " Hz)");
            }
        }
    }

    private static int dominantBin(float[] samples, int offset, int fftSize) {
        double[] win = FastFourierTransform.hannWindow(fftSize);
        double[] real = new double[fftSize];
        double[] imag = new double[fftSize];
        for (int i = 0; i < fftSize && offset + i < samples.length; i++) {
            real[i] = samples[offset + i] * win[i];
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
        return bestK;
    }

    private record RawJOrbisResult(float[] rawFloats, int sampleRate, int channels, long eosGranulePos) {
    }

    private static RawJOrbisResult decodeRawJOrbisForParity(byte[] data) throws IOException {
        SyncState oy = new SyncState();
        StreamState os = new StreamState();
        Page og = new Page();
        Packet op = new Packet();
        Info vi = new Info();
        Comment vc = new Comment();
        DspState vd = new DspState();
        Block vb = new Block(vd);
        oy.init();
        vi.init();
        vc.init();
        try {
            int pos = 0;
            int firstChunk = Math.min(4096, data.length);
            int idx = oy.buffer(firstChunk);
            System.arraycopy(data, 0, oy.data, idx, firstChunk);
            oy.wrote(firstChunk);
            pos = firstChunk;

            assertEquals(1, oy.pageout(og));
            os.init(og.serialno());
            assertTrue(os.pagein(og) >= 0);
            assertEquals(1, os.packetout(op));
            assertTrue(vi.synthesis_headerin(vc, op) >= 0);

            int headers = 1;
            while (headers < 3) {
                int r = oy.pageout(og);
                if (r == 0) {
                    int c = Math.min(4096, data.length - pos);
                    assertTrue(c > 0);
                    int b = oy.buffer(c);
                    System.arraycopy(data, pos, oy.data, b, c);
                    oy.wrote(c);
                    pos += c;
                    continue;
                }
                if (r == 1) {
                    os.pagein(og);
                    while (headers < 3 && os.packetout(op) == 1) {
                        assertTrue(vi.synthesis_headerin(vc, op) >= 0);
                        headers++;
                    }
                }
            }

            vd.synthesis_init(vi);
            vb.init(vd);
            float[][][] pcmOut = new float[1][][];
            int[] idxOut = new int[vi.channels];
            float[] out = new float[65536];
            int count = 0;
            long eosGp = -1L;
            boolean eos = false;
            while (!eos) {
                int r = oy.pageout(og);
                if (r == 0) {
                    if (pos >= data.length) {
                        break;
                    }
                    int c = Math.min(4096, data.length - pos);
                    int b = oy.buffer(c);
                    System.arraycopy(data, pos, oy.data, b, c);
                    oy.wrote(c);
                    pos += c;
                    continue;
                }
                if (r == -1) {
                    continue;
                }
                if (og.eos() != 0) {
                    if (og.granulepos() > 0L) {
                        eosGp = og.granulepos();
                    }
                    eos = true;
                }
                os.pagein(og);
                while (os.packetout(op) == 1) {
                    if (vb.synthesis(op) == 0) {
                        vd.synthesis_blockin(vb);
                    }
                    int avail;
                    while ((avail = vd.synthesis_pcmout(pcmOut, idxOut)) > 0) {
                        if (count + avail > out.length) {
                            out = java.util.Arrays.copyOf(out, Math.max(out.length * 2, count + avail));
                        }
                        for (int i = 0; i < avail; i++) {
                            if (vi.channels == 1) {
                                out[count++] = pcmOut[0][0][idxOut[0] + i];
                            } else {
                                float sum = 0.0f;
                                for (int ch = 0; ch < vi.channels; ch++) {
                                    sum += pcmOut[0][ch][idxOut[ch] + i];
                                }
                                out[count++] = sum / vi.channels;
                            }
                        }
                        vd.synthesis_read(avail);
                    }
                }
            }
            return new RawJOrbisResult(java.util.Arrays.copyOf(out, count), vi.rate, vi.channels, eosGp);
        } finally {
            vb.clear();
            vd.clear();
            os.clear();
            vi.clear();
            oy.clear();
        }
    }
}
