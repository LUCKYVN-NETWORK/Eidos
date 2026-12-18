package me.stella.eidos.effects.sfx.dictionary;

import me.stella.eidos.effects.sfx.codec.ClientDecodedWave;
import me.stella.eidos.effects.sfx.codec.OggVorbisDecoderSupport;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Shared test builder constructing deterministic synthetic {@link EsdxIndex} and {@code .eswb} wave banks
 * from non-Mojang synthetic Ogg Vorbis fixtures.
 */
public final class SyntheticDictionaryFixtures {

    public record WaveSpec(
            String resourcePath,
            byte[] oggBytes,
            ClientDecodedWave decoded,
            WaveDescriptorExtractor.ExtractedDescriptor descriptor,
            byte[] sha1,
            boolean deniedGameplay
    ) {
    }

    public record EventSpec(
            String key,
            boolean hasSubtitle,
            boolean deniedGameplay,
            List<LeafSpec> leaves
    ) {
    }

    public record LeafSpec(
            int waveIdx,
            float volumeMultiplier,
            float pitchMultiplier,
            int attenuationDistance,
            int seedAttempt,
            byte leafFlags
    ) {
    }

    public record DictionaryBundle(EsdxIndex index, byte[] esdxBytes, byte[] eswbBytes, List<WaveSpec> waves) {
    }

    private SyntheticDictionaryFixtures() {
    }

    public static byte[] loadResource(String path) throws IOException {
        try (InputStream in = SyntheticDictionaryFixtures.class.getResourceAsStream(path)) {
            if (in == null) {
                throw new IOException("Missing test resource: " + path);
            }
            return in.readAllBytes();
        }
    }

    public static WaveSpec waveFromResource(String resourcePath, boolean deniedGameplay) throws IOException {
        byte[] ogg = loadResource(resourcePath);
        ClientDecodedWave decoded = OggVorbisDecoderSupport.decodeClientNative(ogg, () -> false);
        WaveDescriptorExtractor.ExtractedDescriptor desc = WaveDescriptorExtractor.extract(decoded);
        return new WaveSpec(resourcePath, ogg, decoded, desc, sha1(ogg), deniedGameplay);
    }

    /**
     * Builds a realistic multi-sound synthetic dictionary covering bass, harp, flute (44.1 kHz), chime,
     * bit, kick, snare, hat, stereo ambient, plus gameplay-denied and subtitled variants.
     */
    public static DictionaryBundle buildRichSyntheticDictionary(String mcVersion) throws IOException {
        List<WaveSpec> waves = List.of(
                waveFromResource("/sfx/synthetic/synth_bass_110.ogg", false),     // 0
                waveFromResource("/sfx/synthetic/synth_harp_440.ogg", false),     // 1
                waveFromResource("/sfx/synthetic/synth_flute_660.ogg", false),    // 2
                waveFromResource("/sfx/synthetic/synth_chime_1320.ogg", false),   // 3
                waveFromResource("/sfx/synthetic/synth_bit_440.ogg", false),      // 4
                waveFromResource("/sfx/synthetic/synth_kick.ogg", false),         // 5
                waveFromResource("/sfx/synthetic/synth_snare.ogg", false),        // 6
                waveFromResource("/sfx/synthetic/synth_hat.ogg", false),          // 7
                waveFromResource("/sfx/synthetic/synth_stereo_pad.ogg", false)    // 8 (stereo -> excluded)
        );

        List<EventSpec> events = List.of(
                new EventSpec("eidos:synth.bass", false, false, List.of(
                        new LeafSpec(0, 1.0f, 1.0f, 16, 0, (byte) 0)
                )),
                new EventSpec("eidos:synth.harp", false, false, List.of(
                        new LeafSpec(1, 0.8f, 0.8f, 16, 0, (byte) 0),
                        new LeafSpec(1, 1.0f, 1.0f, 20, 1, (byte) 0)
                )),
                new EventSpec("eidos:synth.harp_subtitled", true, false, List.of(
                        new LeafSpec(1, 1.0f, 1.0f, 16, 0, (byte) 0)
                )),
                new EventSpec("eidos:synth.flute", false, false, List.of(
                        new LeafSpec(2, 1.0f, 1.0f, 24, 0, (byte) 0)
                )),
                new EventSpec("eidos:synth.chime", false, false, List.of(
                        new LeafSpec(3, 1.0f, 1.0f, 24, 0, (byte) 0)
                )),
                new EventSpec("eidos:synth.bit", false, false, List.of(
                        new LeafSpec(4, 1.0f, 1.0f, 16, 0, (byte) 0)
                )),
                new EventSpec("eidos:synth.kick", false, false, List.of(
                        new LeafSpec(5, 1.0f, 1.0f, 16, 0, (byte) 0)
                )),
                new EventSpec("eidos:synth.snare", false, false, List.of(
                        new LeafSpec(6, 1.0f, 1.0f, 16, 0, (byte) 0)
                )),
                new EventSpec("eidos:synth.hat", false, false, List.of(
                        new LeafSpec(7, 1.0f, 1.0f, 12, 0, (byte) 0)
                )),
                new EventSpec("eidos:synth.stereo_pad", false, false, List.of(
                        new LeafSpec(8, 1.0f, 1.0f, 32, 0, (byte) 0)
                )),
                new EventSpec("minecraft:entity.creeper.primed", true, true, List.of(
                        new LeafSpec(1, 1.0f, 1.0f, 16, 0, (byte) 0)
                ))
        );

        return assemble(mcVersion, waves, events);
    }

    public static DictionaryBundle assemble(String mcVersion,
                                            List<WaveSpec> waves,
                                            List<EventSpec> events) throws IOException {
        ClientSoundMirror.GainModel gainModel = ClientSoundMirror.GainModel.forMcVersion(mcVersion);
        int waveCount = waves.size();
        int eventCount = events.size();

        long[] waveBankOff = new long[waveCount];
        int[] waveBankLen = new int[waveCount];
        long cursor = EsdxFormat.ESWB_HEADER_BYTES;
        for (int w = 0; w < waveCount; w++) {
            byte[] ogg = waves.get(w).oggBytes();
            waveBankOff[w] = cursor;
            waveBankLen[w] = ogg.length;
            cursor += ogg.length;
        }
        long totalBankBytes = cursor;

        ByteArrayOutputStream eswbOut = new ByteArrayOutputStream((int) totalBankBytes);
        ByteBuffer hdr = ByteBuffer.allocate(EsdxFormat.ESWB_HEADER_BYTES).order(ByteOrder.LITTLE_ENDIAN);
        hdr.put(EsdxFormat.ESWB_MAGIC);
        hdr.putInt(EsdxFormat.ESWB_VERSION);
        hdr.putInt(waveCount);
        hdr.putInt(0);
        hdr.putLong(totalBankBytes);
        hdr.putLong(0L);
        eswbOut.write(hdr.array());
        for (WaveSpec w : waves) {
            eswbOut.write(w.oggBytes());
        }
        byte[] eswbBytes = eswbOut.toByteArray();

        String[] eventKeys = new String[eventCount];
        int[] eventFirstLeaf = new int[eventCount];
        int[] eventLeafCount = new int[eventCount];
        int[] eventTotalWeight = new int[eventCount];
        byte[] eventFlags = new byte[eventCount];

        List<Integer> leafEv = new ArrayList<>();
        List<Integer> leafWv = new ArrayList<>();
        List<Float> leafVol = new ArrayList<>();
        List<Float> leafPitch = new ArrayList<>();
        List<Integer> leafAtt = new ArrayList<>();
        List<Integer> leafSeed = new ArrayList<>();
        List<Byte> leafFlags = new ArrayList<>();

        for (int e = 0; e < eventCount; e++) {
            EventSpec ev = events.get(e);
            eventKeys[e] = ev.key();
            eventFirstLeaf[e] = leafEv.size();
            eventLeafCount[e] = ev.leaves().size();
            eventTotalWeight[e] = Math.max(1, ev.leaves().size());
            byte ef = 0;
            if (ev.hasSubtitle()) {
                ef |= EsdxFormat.EVENT_HAS_SUBTITLE;
            }
            if (ev.deniedGameplay() || GameplaySignalFilter.isDenied(ev.key())) {
                ef |= EsdxFormat.EVENT_DENIED_GAMEPLAY;
            }
            boolean hasStereo = false;
            List<ClientSoundMirror.SoundEntry> mirrorEntries = new ArrayList<>(ev.leaves().size());
            for (int li = 0; li < ev.leaves().size(); li++) {
                LeafSpec l = ev.leaves().get(li);
                mirrorEntries.add(ClientSoundMirror.SoundEntry.file(
                        "leaf-" + li,
                        l.volumeMultiplier(),
                        l.pitchMultiplier(),
                        1,
                        l.attenuationDistance(),
                        (l.leafFlags() & EsdxFormat.LEAF_STREAM) != 0));
            }
            Map<String, ClientSoundMirror.SoundEventDef> evGraph = Map.of(
                    ev.key(), new ClientSoundMirror.SoundEventDef(ev.key(), mirrorEntries, ev.hasSubtitle() ? "sub" : null));
            for (int li = 0; li < ev.leaves().size(); li++) {
                LeafSpec l = ev.leaves().get(li);
                if (waves.get(l.waveIdx()).decoded().channels() > 1) {
                    hasStereo = true;
                }
                int attempt = l.seedAttempt();
                ClientSoundMirror.ResolvedSound check = attempt >= 0
                        ? ClientSoundMirror.resolve(evGraph, ev.key(), ClientSoundMirror.seedForAttempt(attempt))
                        : null;
                if (check == null || check.leafIndex() != li) {
                    attempt = ClientSoundMirror.solveSeedAttempt(
                            evGraph, ev.key(), li, ClientSoundMirror.DEFAULT_MAX_SEED_ATTEMPTS);
                }
                leafEv.add(e);
                leafWv.add(l.waveIdx());
                leafVol.add(l.volumeMultiplier());
                leafPitch.add(l.pitchMultiplier());
                leafAtt.add(l.attenuationDistance());
                leafSeed.add(attempt);
                leafFlags.add(l.leafFlags());
            }
            if (hasStereo) {
                ef |= EsdxFormat.EVENT_STEREO_PRESENT;
            }
            eventFlags[e] = ef;
        }

        byte[] waveSha1 = new byte[waveCount * EsdxFormat.SHA1_BYTES];
        int[] waveSampleRate = new int[waveCount];
        byte[] waveChannels = new byte[waveCount];
        int[] waveFrames = new int[waveCount];
        float[] wavePeak = new float[waveCount];
        float[] waveRmsDb = new float[waveCount];
        byte[] waveFlags = new byte[waveCount];

        byte[] descPitchInvariant = new byte[waveCount * EsdxFormat.PITCH_INVARIANT_BYTES];
        float[] descLogCentroid = new float[waveCount];
        float[] descLogF0 = new float[waveCount];
        float[] descDurationMs = new float[waveCount];
        float[] descAttackMs = new float[waveCount];
        float[] descT20Ms = new float[waveCount];
        byte[] descSpectrum64 = new byte[waveCount * EsdxFormat.SPECTRUM_BINS];
        byte[] descHeadEnv256 = new byte[waveCount * EsdxFormat.HEAD_ENV_BYTES];
        byte[] descFullEnv32 = new byte[waveCount * EsdxFormat.FULL_ENV_POINTS];

        for (int w = 0; w < waveCount; w++) {
            WaveSpec ws = waves.get(w);
            System.arraycopy(ws.sha1(), 0, waveSha1, w * EsdxFormat.SHA1_BYTES, EsdxFormat.SHA1_BYTES);
            waveSampleRate[w] = ws.decoded().sampleRate();
            waveChannels[w] = (byte) ws.decoded().channels();
            waveFrames[w] = ws.decoded().frameCount();
            wavePeak[w] = ws.descriptor().peak();
            waveRmsDb[w] = ws.descriptor().rmsDb();
            byte wf = 0;
            if (ws.decoded().channels() > 1) {
                wf |= EsdxFormat.WAVE_STEREO;
            }
            if (ws.deniedGameplay()) {
                wf |= EsdxFormat.WAVE_DENIED_GAMEPLAY;
            }
            waveFlags[w] = wf;

            WaveDescriptorExtractor.ExtractedDescriptor d = ws.descriptor();
            System.arraycopy(d.pitchInvariant32(), 0, descPitchInvariant,
                    w * EsdxFormat.PITCH_INVARIANT_BYTES, EsdxFormat.PITCH_INVARIANT_BYTES);
            descLogCentroid[w] = d.logCentroid();
            descLogF0[w] = d.logF0();
            descDurationMs[w] = d.durationMs();
            descAttackMs[w] = d.attackMs();
            descT20Ms[w] = d.t20Ms();
            System.arraycopy(d.spectrum64(), 0, descSpectrum64, w * EsdxFormat.SPECTRUM_BINS, EsdxFormat.SPECTRUM_BINS);
            System.arraycopy(d.headEnv256(), 0, descHeadEnv256, w * EsdxFormat.HEAD_ENV_BYTES, EsdxFormat.HEAD_ENV_BYTES);
            System.arraycopy(d.fullEnv32(), 0, descFullEnv32, w * EsdxFormat.FULL_ENV_POINTS, EsdxFormat.FULL_ENV_POINTS);
        }

        EsdxIndex rawIndex = new EsdxIndex(
                mcVersion,
                "synthetic-test",
                "0000000000000000000000000000000000000000",
                EsdxFormat.ANALYZER_VERSION,
                gainModel,
                "",
                eventKeys,
                eventFirstLeaf,
                eventLeafCount,
                eventTotalWeight,
                eventFlags,
                toIntArray(leafEv),
                toIntArray(leafWv),
                toFloatArray(leafVol),
                toFloatArray(leafPitch),
                toIntArray(leafAtt),
                toIntArray(leafSeed),
                toByteArray(leafFlags),
                waveSha1,
                waveBankOff,
                waveBankLen,
                waveSampleRate,
                waveChannels,
                waveFrames,
                wavePeak,
                waveRmsDb,
                waveFlags,
                descPitchInvariant,
                descLogCentroid,
                descLogF0,
                descDurationMs,
                descAttackMs,
                descT20Ms,
                descSpectrum64,
                descHeadEnv256,
                descFullEnv32
        );

        byte[] esdxBytes = EsdxWriter.encode(rawIndex);
        EsdxIndex decoded = EsdxReader.decode(esdxBytes);
        return new DictionaryBundle(decoded, esdxBytes, eswbBytes, waves);
    }

    public static Map<String, byte[]> sha1ToBytesMap(List<WaveSpec> waves) {
        Map<String, byte[]> map = new LinkedHashMap<>();
        for (WaveSpec w : waves) {
            map.put(hex(w.sha1()), w.oggBytes());
        }
        return map;
    }

    public static byte[] sha1(byte[] bytes) {
        try {
            return MessageDigest.getInstance("SHA-1").digest(bytes);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    public static String hex(byte[] bytes) {
        StringBuilder sb = new StringBuilder(bytes.length * 2);
        for (byte b : bytes) {
            sb.append(Character.forDigit((b >>> 4) & 0xF, 16));
            sb.append(Character.forDigit(b & 0xF, 16));
        }
        return sb.toString();
    }

    private static int[] toIntArray(List<Integer> list) {
        int[] out = new int[list.size()];
        for (int i = 0; i < list.size(); i++) {
            out[i] = list.get(i);
        }
        return out;
    }

    private static float[] toFloatArray(List<Float> list) {
        float[] out = new float[list.size()];
        for (int i = 0; i < list.size(); i++) {
            out[i] = list.get(i);
        }
        return out;
    }

    private static byte[] toByteArray(List<Byte> list) {
        byte[] out = new byte[list.size()];
        for (int i = 0; i < list.size(); i++) {
            out[i] = list.get(i);
        }
        return out;
    }
}
