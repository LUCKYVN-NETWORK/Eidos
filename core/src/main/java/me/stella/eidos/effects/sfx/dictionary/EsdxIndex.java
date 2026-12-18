package me.stella.eidos.effects.sfx.dictionary;

import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.Nullable;

import java.util.Arrays;
import java.util.HexFormat;
import java.util.Objects;

/**
 * Engine-only immutable struct-of-arrays representation of an {@code .esdx} vanilla sound dictionary.
 * <p>
 * Provides O(1) open-addressing event lookup and contiguous primitive arrays for cache-friendly
 * acoustic search without per-entry heap objects.
 */
@ApiStatus.Internal
public final class EsdxIndex {

    private final String mcVersion;
    private final String assetIndexId;
    private final String assetIndexSha1;
    private final int analyzerVersion;
    private final ClientSoundMirror.GainModel gainModel;
    private final String sha256;

    // STRS
    private final String[] eventKeys;
    private final String[] hashKeys;
    private final int[] hashIds;
    private final int hashMask;

    // EVNT
    private final int[] eventFirstLeaf;
    private final int[] eventLeafCount;
    private final int[] eventTotalWeight;
    private final byte[] eventFlags;

    // LEAF
    private final int[] leafEventId;
    private final int[] leafWaveId;
    private final float[] leafVolumeMultiplier;
    private final float[] leafPitchMultiplier;
    private final int[] leafAttenuationDistance;
    private final int[] leafSeedAttempt;
    private final byte[] leafFlags;

    // WAVE
    private final int waveCount;
    private final byte[] waveSha1;
    private final long[] waveBankOff;
    private final int[] waveBankLen;
    private final int[] waveSampleRate;
    private final byte[] waveChannels;
    private final int[] waveFrames;
    private final float[] wavePeak;
    private final float[] waveRmsDb;
    private final byte[] waveFlags;

    // DESC
    private final byte[] descPitchInvariant;
    private final float[] descLogCentroid;
    private final float[] descLogF0;
    private final float[] descDurationMs;
    private final float[] descAttackMs;
    private final float[] descT20Ms;
    private final byte[] descSpectrum64;
    private final byte[] descHeadEnv256;
    private final byte[] descFullEnv32;

    // Reverse CSR index: waveId -> leafIds
    private final int[] waveLeafOffsets;
    private final int[] waveLeafIds;
    private final long totalBankBytes;

    public EsdxIndex(String mcVersion,
                     String assetIndexId,
                     String assetIndexSha1,
                     int analyzerVersion,
                     ClientSoundMirror.GainModel gainModel,
                     String sha256,
                     String[] eventKeys,
                     int[] eventFirstLeaf,
                     int[] eventLeafCount,
                     int[] eventTotalWeight,
                     byte[] eventFlags,
                     int[] leafEventId,
                     int[] leafWaveId,
                     float[] leafVolumeMultiplier,
                     float[] leafPitchMultiplier,
                     int[] leafAttenuationDistance,
                     int[] leafSeedAttempt,
                     byte[] leafFlags,
                     byte[] waveSha1,
                     long[] waveBankOff,
                     int[] waveBankLen,
                     int[] waveSampleRate,
                     byte[] waveChannels,
                     int[] waveFrames,
                     float[] wavePeak,
                     float[] waveRmsDb,
                     byte[] waveFlags,
                     byte[] descPitchInvariant,
                     float[] descLogCentroid,
                     float[] descLogF0,
                     float[] descDurationMs,
                     float[] descAttackMs,
                     float[] descT20Ms,
                     byte[] descSpectrum64,
                     byte[] descHeadEnv256,
                     byte[] descFullEnv32) {
        this.mcVersion = Objects.requireNonNull(mcVersion, "mcVersion cannot be null");
        this.assetIndexId = Objects.requireNonNull(assetIndexId, "assetIndexId cannot be null");
        this.assetIndexSha1 = Objects.requireNonNull(assetIndexSha1, "assetIndexSha1 cannot be null");
        this.analyzerVersion = analyzerVersion;
        this.gainModel = Objects.requireNonNull(gainModel, "gainModel cannot be null");
        this.sha256 = sha256 == null ? "" : sha256;

        this.eventKeys = Objects.requireNonNull(eventKeys, "eventKeys cannot be null");
        int evCount = eventKeys.length;
        this.eventFirstLeaf = checkLen(eventFirstLeaf, evCount, "eventFirstLeaf");
        this.eventLeafCount = checkLen(eventLeafCount, evCount, "eventLeafCount");
        this.eventTotalWeight = checkLen(eventTotalWeight, evCount, "eventTotalWeight");
        this.eventFlags = checkLen(eventFlags, evCount, "eventFlags");

        int lfCount = Objects.requireNonNull(leafEventId, "leafEventId cannot be null").length;
        this.leafEventId = leafEventId;
        this.leafWaveId = checkLen(leafWaveId, lfCount, "leafWaveId");
        this.leafVolumeMultiplier = checkLen(leafVolumeMultiplier, lfCount, "leafVolumeMultiplier");
        this.leafPitchMultiplier = checkLen(leafPitchMultiplier, lfCount, "leafPitchMultiplier");
        this.leafAttenuationDistance = checkLen(leafAttenuationDistance, lfCount, "leafAttenuationDistance");
        this.leafSeedAttempt = checkLen(leafSeedAttempt, lfCount, "leafSeedAttempt");
        this.leafFlags = checkLen(leafFlags, lfCount, "leafFlags");

        this.waveCount = Objects.requireNonNull(waveBankLen, "waveBankLen cannot be null").length;
        if (Objects.requireNonNull(waveSha1, "waveSha1").length != waveCount * EsdxFormat.SHA1_BYTES) {
            throw new IllegalArgumentException("waveSha1 length mismatch");
        }
        this.waveSha1 = waveSha1;
        this.waveBankOff = checkLen(waveBankOff, waveCount, "waveBankOff");
        this.waveBankLen = waveBankLen;
        this.waveSampleRate = checkLen(waveSampleRate, waveCount, "waveSampleRate");
        this.waveChannels = checkLen(waveChannels, waveCount, "waveChannels");
        this.waveFrames = checkLen(waveFrames, waveCount, "waveFrames");
        this.wavePeak = checkLen(wavePeak, waveCount, "wavePeak");
        this.waveRmsDb = checkLen(waveRmsDb, waveCount, "waveRmsDb");
        this.waveFlags = checkLen(waveFlags, waveCount, "waveFlags");

        this.descPitchInvariant = checkLen(descPitchInvariant, waveCount * EsdxFormat.PITCH_INVARIANT_BYTES, "descPitchInvariant");
        this.descLogCentroid = checkLen(descLogCentroid, waveCount, "descLogCentroid");
        this.descLogF0 = checkLen(descLogF0, waveCount, "descLogF0");
        this.descDurationMs = checkLen(descDurationMs, waveCount, "descDurationMs");
        this.descAttackMs = checkLen(descAttackMs, waveCount, "descAttackMs");
        this.descT20Ms = checkLen(descT20Ms, waveCount, "descT20Ms");
        this.descSpectrum64 = checkLen(descSpectrum64, waveCount * EsdxFormat.SPECTRUM_BINS, "descSpectrum64");
        this.descHeadEnv256 = checkLen(descHeadEnv256, waveCount * EsdxFormat.HEAD_ENV_BYTES, "descHeadEnv256");
        this.descFullEnv32 = checkLen(descFullEnv32, waveCount * EsdxFormat.FULL_ENV_POINTS, "descFullEnv32");

        // Build O(1) open-addressing event key table
        int cap = Integer.highestOneBit(Math.max(16, evCount * 2) - 1) << 1;
        this.hashMask = cap - 1;
        this.hashKeys = new String[cap];
        this.hashIds = new int[cap];
        Arrays.fill(this.hashIds, -1);
        for (int i = 0; i < evCount; i++) {
            String key = Objects.requireNonNull(eventKeys[i], "eventKeys[" + i + "]");
            int slot = mixHash(key.hashCode()) & hashMask;
            while (hashKeys[slot] != null) {
                if (hashKeys[slot].equals(key)) {
                    break;
                }
                slot = (slot + 1) & hashMask;
            }
            hashKeys[slot] = key;
            hashIds[slot] = i;
        }

        // Build reverse CSR wave -> leaf lookup and compute total expected .eswb size
        int[] counts = new int[waveCount];
        for (int l = 0; l < lfCount; l++) {
            int wid = leafWaveId[l];
            if (wid >= 0 && wid < waveCount) {
                counts[wid]++;
            }
        }
        this.waveLeafOffsets = new int[waveCount + 1];
        int running = 0;
        for (int w = 0; w < waveCount; w++) {
            waveLeafOffsets[w] = running;
            running += counts[w];
        }
        waveLeafOffsets[waveCount] = running;
        this.waveLeafIds = new int[running];
        int[] cursor = Arrays.copyOf(waveLeafOffsets, waveCount);
        for (int l = 0; l < lfCount; l++) {
            int wid = leafWaveId[l];
            if (wid >= 0 && wid < waveCount) {
                waveLeafIds[cursor[wid]++] = l;
            }
        }

        long maxEnd = EsdxFormat.ESWB_HEADER_BYTES;
        for (int w = 0; w < waveCount; w++) {
            long end = waveBankOff[w] + Integer.toUnsignedLong(waveBankLen[w]);
            if (end > maxEnd) {
                maxEnd = end;
            }
        }
        this.totalBankBytes = maxEnd;
    }

    public EsdxIndex withSha256(String sha256) {
        return new EsdxIndex(
                mcVersion, assetIndexId, assetIndexSha1, analyzerVersion, gainModel, sha256,
                eventKeys, eventFirstLeaf, eventLeafCount, eventTotalWeight, eventFlags,
                leafEventId, leafWaveId, leafVolumeMultiplier, leafPitchMultiplier,
                leafAttenuationDistance, leafSeedAttempt, leafFlags,
                waveSha1, waveBankOff, waveBankLen, waveSampleRate, waveChannels,
                waveFrames, wavePeak, waveRmsDb, waveFlags,
                descPitchInvariant, descLogCentroid, descLogF0, descDurationMs, descAttackMs, descT20Ms,
                descSpectrum64, descHeadEnv256, descFullEnv32
        );
    }

    private static int mixHash(int h) {
        h ^= (h >>> 16);
        h *= 0x85EBCA6B;
        h ^= (h >>> 13);
        return h;
    }

    private static int[] checkLen(int[] arr, int expected, String name) {
        if (Objects.requireNonNull(arr, name).length != expected) {
            throw new IllegalArgumentException(name + " length " + arr.length + " != " + expected);
        }
        return arr;
    }

    private static long[] checkLen(long[] arr, int expected, String name) {
        if (Objects.requireNonNull(arr, name).length != expected) {
            throw new IllegalArgumentException(name + " length " + arr.length + " != " + expected);
        }
        return arr;
    }

    private static float[] checkLen(float[] arr, int expected, String name) {
        if (Objects.requireNonNull(arr, name).length != expected) {
            throw new IllegalArgumentException(name + " length " + arr.length + " != " + expected);
        }
        return arr;
    }

    private static byte[] checkLen(byte[] arr, int expected, String name) {
        if (Objects.requireNonNull(arr, name).length != expected) {
            throw new IllegalArgumentException(name + " length " + arr.length + " != " + expected);
        }
        return arr;
    }

    public String mcVersion() {
        return mcVersion;
    }

    public String assetIndexId() {
        return assetIndexId;
    }

    public String assetIndexSha1() {
        return assetIndexSha1;
    }

    public int analyzerVersion() {
        return analyzerVersion;
    }

    public ClientSoundMirror.GainModel gainModel() {
        return gainModel;
    }

    public String sha256() {
        return sha256;
    }

    public String sha16Prefix() {
        return sha256.length() >= 16 ? sha256.substring(0, 16) : sha256;
    }

    public int eventCount() {
        return eventKeys.length;
    }

    public int leafCount() {
        return leafEventId.length;
    }

    public int waveCount() {
        return waveCount;
    }

    public long totalBankBytes() {
        return totalBankBytes;
    }

    /** O(1) open-addressing lookup for {@code eventKey}, returning {@code -1} if absent. */
    public int findEvent(@Nullable String eventKey) {
        if (eventKey == null || eventKeys.length == 0) {
            return -1;
        }
        int slot = mixHash(eventKey.hashCode()) & hashMask;
        while (true) {
            String candidate = hashKeys[slot];
            if (candidate == null) {
                return -1;
            }
            if (candidate.equals(eventKey)) {
                return hashIds[slot];
            }
            slot = (slot + 1) & hashMask;
        }
    }

    public String eventKey(int eventId) {
        return eventKeys[eventId];
    }

    public int eventFirstLeaf(int eventId) {
        return eventFirstLeaf[eventId];
    }

    public int eventLeafCount(int eventId) {
        return eventLeafCount[eventId];
    }

    public int eventTotalWeight(int eventId) {
        return eventTotalWeight[eventId];
    }

    public byte eventFlags(int eventId) {
        return eventFlags[eventId];
    }

    public boolean eventHasSubtitle(int eventId) {
        return (eventFlags[eventId] & EsdxFormat.EVENT_HAS_SUBTITLE) != 0;
    }

    public boolean eventDeniedGameplay(int eventId) {
        return (eventFlags[eventId] & EsdxFormat.EVENT_DENIED_GAMEPLAY) != 0;
    }

    public int leafEventId(int leafId) {
        return leafEventId[leafId];
    }

    public int leafWaveId(int leafId) {
        return leafWaveId[leafId];
    }

    public float leafVolumeMultiplier(int leafId) {
        return leafVolumeMultiplier[leafId];
    }

    public float leafPitchMultiplier(int leafId) {
        return leafPitchMultiplier[leafId];
    }

    public int leafAttenuationDistance(int leafId) {
        return leafAttenuationDistance[leafId];
    }

    public int leafSeedAttempt(int leafId) {
        return leafSeedAttempt[leafId];
    }

    public long leafSeed(int leafId) {
        return ClientSoundMirror.seedForAttempt(leafSeedAttempt[leafId]);
    }

    public byte leafFlags(int leafId) {
        return leafFlags[leafId];
    }

    public String waveSha1Hex(int waveId) {
        int off = waveId * EsdxFormat.SHA1_BYTES;
        return HexFormat.of().formatHex(waveSha1, off, off + EsdxFormat.SHA1_BYTES);
    }

    public byte[] waveSha1Copy(int waveId) {
        int off = waveId * EsdxFormat.SHA1_BYTES;
        return Arrays.copyOfRange(waveSha1, off, off + EsdxFormat.SHA1_BYTES);
    }

    public boolean waveSha1Matches(int waveId, byte[] actualSha1) {
        if (actualSha1 == null || actualSha1.length != EsdxFormat.SHA1_BYTES) {
            return false;
        }
        int off = waveId * EsdxFormat.SHA1_BYTES;
        return Arrays.equals(waveSha1, off, off + EsdxFormat.SHA1_BYTES, actualSha1, 0, EsdxFormat.SHA1_BYTES);
    }

    public long waveBankOffset(int waveId) {
        return waveBankOff[waveId];
    }

    public int waveBankLength(int waveId) {
        return waveBankLen[waveId];
    }

    public int waveSampleRate(int waveId) {
        return waveSampleRate[waveId];
    }

    public int waveChannels(int waveId) {
        return waveChannels[waveId] & 0xFF;
    }

    public int waveFrames(int waveId) {
        return waveFrames[waveId];
    }

    public float wavePeak(int waveId) {
        return wavePeak[waveId];
    }

    public float waveRmsDb(int waveId) {
        return waveRmsDb[waveId];
    }

    public byte waveFlags(int waveId) {
        return waveFlags[waveId];
    }

    public boolean waveIsStereo(int waveId) {
        return (waveFlags[waveId] & EsdxFormat.WAVE_STEREO) != 0 || waveChannels(waveId) > 1;
    }

    public boolean waveDeniedGameplay(int waveId) {
        return (waveFlags[waveId] & EsdxFormat.WAVE_DENIED_GAMEPLAY) != 0;
    }

    public float waveDurationMillis(int waveId) {
        return descDurationMs[waveId];
    }

    public float descLogCentroid(int waveId) {
        return descLogCentroid[waveId];
    }

    public float descLogF0(int waveId) {
        return descLogF0[waveId];
    }

    public float descAttackMs(int waveId) {
        return descAttackMs[waveId];
    }

    public float descT20Ms(int waveId) {
        return descT20Ms[waveId];
    }

    public int pitchInvariantOffset(int waveId) {
        return waveId * EsdxFormat.PITCH_INVARIANT_BYTES;
    }

    public byte[] descPitchInvariantArray() {
        return descPitchInvariant;
    }

    public int spectrumOffset(int waveId) {
        return waveId * EsdxFormat.SPECTRUM_BINS;
    }

    public byte[] descSpectrum64Array() {
        return descSpectrum64;
    }

    public int headEnvOffset(int waveId) {
        return waveId * EsdxFormat.HEAD_ENV_BYTES;
    }

    public byte[] descHeadEnv256Array() {
        return descHeadEnv256;
    }

    public int fullEnvOffset(int waveId) {
        return waveId * EsdxFormat.FULL_ENV_POINTS;
    }

    public byte[] descFullEnv32Array() {
        return descFullEnv32;
    }

    public int waveLeafStart(int waveId) {
        return waveLeafOffsets[waveId];
    }

    public int waveLeafEnd(int waveId) {
        return waveLeafOffsets[waveId + 1];
    }

    public int waveLeafAt(int csrIndex) {
        return waveLeafIds[csrIndex];
    }

    // Raw array accessors for serialization
    byte[] rawWaveSha1() {
        return waveSha1;
    }

    long[] rawWaveBankOff() {
        return waveBankOff;
    }

    int[] rawWaveBankLen() {
        return waveBankLen;
    }

    int[] rawWaveSampleRate() {
        return waveSampleRate;
    }

    byte[] rawWaveChannels() {
        return waveChannels;
    }

    int[] rawWaveFrames() {
        return waveFrames;
    }

    float[] rawWavePeak() {
        return wavePeak;
    }

    float[] rawWaveRmsDb() {
        return waveRmsDb;
    }

    byte[] rawWaveFlags() {
        return waveFlags;
    }

    String[] rawEventKeys() {
        return eventKeys;
    }

    int[] rawEventFirstLeaf() {
        return eventFirstLeaf;
    }

    int[] rawEventLeafCount() {
        return eventLeafCount;
    }

    int[] rawEventTotalWeight() {
        return eventTotalWeight;
    }

    byte[] rawEventFlags() {
        return eventFlags;
    }

    int[] rawLeafEventId() {
        return leafEventId;
    }

    int[] rawLeafWaveId() {
        return leafWaveId;
    }

    float[] rawLeafVolumeMultiplier() {
        return leafVolumeMultiplier;
    }

    float[] rawLeafPitchMultiplier() {
        return leafPitchMultiplier;
    }

    int[] rawLeafAttenuationDistance() {
        return leafAttenuationDistance;
    }

    int[] rawLeafSeedAttempt() {
        return leafSeedAttempt;
    }

    byte[] rawLeafFlags() {
        return leafFlags;
    }

    float[] rawDescLogCentroid() {
        return descLogCentroid;
    }

    float[] rawDescLogF0() {
        return descLogF0;
    }

    float[] rawDescDurationMs() {
        return descDurationMs;
    }

    float[] rawDescAttackMs() {
        return descAttackMs;
    }

    float[] rawDescT20Ms() {
        return descT20Ms;
    }
}
