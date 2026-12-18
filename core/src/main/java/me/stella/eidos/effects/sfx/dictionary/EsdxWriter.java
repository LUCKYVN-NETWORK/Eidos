package me.stella.eidos.effects.sfx.dictionary;

import org.jetbrains.annotations.ApiStatus;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Objects;
import java.util.zip.CRC32;

/**
 * Deterministic little-endian writer for {@code .esdx} dictionary files with per-section CRC32 checksums.
 */
@ApiStatus.Internal
public final class EsdxWriter {

    private static final int SECTION_COUNT = 5;
    private static final int DIR_ENTRY_BYTES = 20;

    private EsdxWriter() {
    }

    /**
     * Serializes {@code index} to {@code target} atomically via a sibling {@code .tmp} file and returns its
     * lowercase SHA-256 hex digest.
     */
    public static String write(EsdxIndex index, Path target) throws IOException {
        Objects.requireNonNull(index, "index cannot be null");
        Objects.requireNonNull(target, "target cannot be null");
        byte[] bytes = encode(index);
        Path parent = target.toAbsolutePath().getParent();
        if (parent != null) {
            Files.createDirectories(parent);
        }
        Path tmp = target.resolveSibling(target.getFileName().toString() + ".tmp");
        try {
            Files.write(tmp, bytes);
            try {
                Files.move(tmp, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } catch (AtomicMoveNotSupportedException ignored) {
                Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING);
            }
        } finally {
            Files.deleteIfExists(tmp);
        }
        return sha256Hex(bytes);
    }

    /**
     * Serializes {@code index} to {@code out} and returns its lowercase SHA-256 hex digest.
     */
    public static String write(EsdxIndex index, OutputStream out) throws IOException {
        Objects.requireNonNull(index, "index cannot be null");
        Objects.requireNonNull(out, "out cannot be null");
        byte[] bytes = encode(index);
        out.write(bytes);
        return sha256Hex(bytes);
    }

    /**
     * Encodes {@code index} into deterministic little-endian {@code ESDX} bytes.
     */
    public static byte[] encode(EsdxIndex index) {
        Objects.requireNonNull(index, "index cannot be null");

        byte[] strs = encodeStrs(index);
        byte[] evnt = encodeEvnt(index);
        byte[] leaf = encodeLeaf(index);
        byte[] wave = encodeWave(index);
        byte[] desc = encodeDesc(index);

        byte[] mcBytes = index.mcVersion().getBytes(StandardCharsets.UTF_8);
        byte[] idBytes = index.assetIndexId().getBytes(StandardCharsets.UTF_8);
        byte[] shaBytes = index.assetIndexSha1().getBytes(StandardCharsets.UTF_8);

        int headerFixed = 4 + 4 + 4 + 4
                + 2 + mcBytes.length
                + 2 + idBytes.length
                + 2 + shaBytes.length
                + 4;
        int dirOffset = headerFixed;
        int dataStart = dirOffset + SECTION_COUNT * DIR_ENTRY_BYTES;

        int[] tags = {
                EsdxFormat.TAG_STRS,
                EsdxFormat.TAG_EVNT,
                EsdxFormat.TAG_LEAF,
                EsdxFormat.TAG_WAVE,
                EsdxFormat.TAG_DESC
        };
        byte[][] sections = {strs, evnt, leaf, wave, desc};
        long[] offsets = new long[SECTION_COUNT];
        int[] crcs = new int[SECTION_COUNT];

        long cursor = dataStart;
        for (int i = 0; i < SECTION_COUNT; i++) {
            offsets[i] = cursor;
            cursor += sections[i].length;
            crcs[i] = crc32(sections[i]);
        }

        byte[] out = new byte[(int) cursor];
        ByteBuffer buf = ByteBuffer.wrap(out).order(ByteOrder.LITTLE_ENDIAN);

        buf.put(EsdxFormat.ESDX_MAGIC);
        buf.putInt(EsdxFormat.FORMAT_VERSION);
        buf.putInt(index.analyzerVersion());
        buf.put((byte) index.gainModel().ordinal());
        buf.put((byte) 0);
        buf.put((byte) 0);
        buf.put((byte) 0);
        putUtf8Short(buf, mcBytes);
        putUtf8Short(buf, idBytes);
        putUtf8Short(buf, shaBytes);
        buf.putInt(SECTION_COUNT);

        for (int i = 0; i < SECTION_COUNT; i++) {
            buf.putInt(tags[i]);
            buf.putLong(offsets[i]);
            buf.putInt(sections[i].length);
            buf.putInt(crcs[i]);
        }

        for (byte[] sec : sections) {
            buf.put(sec);
        }
        return out;
    }

    private static byte[] encodeStrs(EsdxIndex index) {
        String[] keys = index.rawEventKeys();
        ByteArrayOutputStream utf8 = new ByteArrayOutputStream(keys.length * 24);
        int[] offsets = new int[keys.length + 1];
        for (int i = 0; i < keys.length; i++) {
            offsets[i] = utf8.size();
            byte[] bytes = keys[i].getBytes(StandardCharsets.UTF_8);
            utf8.write(bytes, 0, bytes.length);
        }
        offsets[keys.length] = utf8.size();
        byte[] blob = utf8.toByteArray();

        ByteBuffer buf = ByteBuffer.allocate(4 + offsets.length * 4 + blob.length).order(ByteOrder.LITTLE_ENDIAN);
        buf.putInt(keys.length);
        for (int off : offsets) {
            buf.putInt(off);
        }
        buf.put(blob);
        return buf.array();
    }

    private static byte[] encodeEvnt(EsdxIndex index) {
        int n = index.eventCount();
        ByteBuffer buf = ByteBuffer.allocate(4 + n * 13).order(ByteOrder.LITTLE_ENDIAN);
        buf.putInt(n);
        int[] first = index.rawEventFirstLeaf();
        int[] count = index.rawEventLeafCount();
        int[] weight = index.rawEventTotalWeight();
        byte[] flags = index.rawEventFlags();
        for (int i = 0; i < n; i++) {
            buf.putInt(first[i]);
        }
        for (int i = 0; i < n; i++) {
            buf.putInt(count[i]);
        }
        for (int i = 0; i < n; i++) {
            buf.putInt(weight[i]);
        }
        buf.put(flags);
        return buf.array();
    }

    private static byte[] encodeLeaf(EsdxIndex index) {
        int n = index.leafCount();
        ByteBuffer buf = ByteBuffer.allocate(4 + n * 25).order(ByteOrder.LITTLE_ENDIAN);
        buf.putInt(n);
        int[] evIds = index.rawLeafEventId();
        int[] wIds = index.rawLeafWaveId();
        float[] vols = index.rawLeafVolumeMultiplier();
        float[] pitches = index.rawLeafPitchMultiplier();
        int[] attens = index.rawLeafAttenuationDistance();
        int[] attempts = index.rawLeafSeedAttempt();
        byte[] flags = index.rawLeafFlags();
        for (int i = 0; i < n; i++) {
            buf.putInt(evIds[i]);
        }
        for (int i = 0; i < n; i++) {
            buf.putInt(wIds[i]);
        }
        for (int i = 0; i < n; i++) {
            buf.putFloat(vols[i]);
        }
        for (int i = 0; i < n; i++) {
            buf.putFloat(pitches[i]);
        }
        for (int i = 0; i < n; i++) {
            buf.putInt(attens[i]);
        }
        for (int i = 0; i < n; i++) {
            buf.putInt(attempts[i]);
        }
        buf.put(flags);
        return buf.array();
    }

    private static byte[] encodeWave(EsdxIndex index) {
        int n = index.waveCount();
        int bytesPerWave = EsdxFormat.SHA1_BYTES + 8 + 4 + 4 + 1 + 4 + 4 + 4 + 1;
        ByteBuffer buf = ByteBuffer.allocate(4 + n * bytesPerWave).order(ByteOrder.LITTLE_ENDIAN);
        buf.putInt(n);
        buf.put(index.rawWaveSha1());
        for (long v : index.rawWaveBankOff()) {
            buf.putLong(v);
        }
        for (int v : index.rawWaveBankLen()) {
            buf.putInt(v);
        }
        for (int v : index.rawWaveSampleRate()) {
            buf.putInt(v);
        }
        buf.put(index.rawWaveChannels());
        for (int v : index.rawWaveFrames()) {
            buf.putInt(v);
        }
        for (float v : index.rawWavePeak()) {
            buf.putFloat(v);
        }
        for (float v : index.rawWaveRmsDb()) {
            buf.putFloat(v);
        }
        buf.put(index.rawWaveFlags());
        return buf.array();
    }

    private static byte[] encodeDesc(EsdxIndex index) {
        int n = index.waveCount();
        int scalarBytes = 5 * Float.BYTES;
        int total = 4 + n * (EsdxFormat.PITCH_INVARIANT_BYTES
                + scalarBytes
                + EsdxFormat.SPECTRUM_BINS
                + EsdxFormat.HEAD_ENV_BYTES
                + EsdxFormat.FULL_ENV_POINTS);
        ByteBuffer buf = ByteBuffer.allocate(total).order(ByteOrder.LITTLE_ENDIAN);
        buf.putInt(n);
        buf.put(index.descPitchInvariantArray());
        for (float v : index.rawDescLogCentroid()) {
            buf.putFloat(v);
        }
        for (float v : index.rawDescLogF0()) {
            buf.putFloat(v);
        }
        for (float v : index.rawDescDurationMs()) {
            buf.putFloat(v);
        }
        for (float v : index.rawDescAttackMs()) {
            buf.putFloat(v);
        }
        for (float v : index.rawDescT20Ms()) {
            buf.putFloat(v);
        }
        buf.put(index.descSpectrum64Array());
        buf.put(index.descHeadEnv256Array());
        buf.put(index.descFullEnv32Array());
        return buf.array();
    }

    private static void putUtf8Short(ByteBuffer buf, byte[] bytes) {
        if (bytes.length > 65535) {
            throw new IllegalArgumentException("Header string too long: " + bytes.length);
        }
        buf.putShort((short) bytes.length);
        buf.put(bytes);
    }

    static int crc32(byte[] data) {
        CRC32 crc = new CRC32();
        crc.update(data, 0, data.length);
        return (int) crc.getValue();
    }

    static String sha256Hex(byte[] data) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(md.digest(data));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 unavailable", e);
        }
    }
}
