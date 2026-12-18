package me.stella.eidos.effects.sfx.dictionary;

import org.jetbrains.annotations.ApiStatus;

import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Objects;
import java.util.zip.CRC32;

/**
 * Validating little-endian reader for {@code .esdx} dictionary files with per-section CRC32 verification.
 */
@ApiStatus.Internal
public final class EsdxReader {

    private EsdxReader() {
    }

    public static EsdxIndex read(Path path) throws IOException {
        Objects.requireNonNull(path, "path cannot be null");
        return decode(Files.readAllBytes(path));
    }

    public static EsdxIndex read(InputStream in) throws IOException {
        Objects.requireNonNull(in, "in cannot be null");
        return decode(in.readAllBytes());
    }

    public static EsdxIndex decode(byte[] bytes) throws IOException {
        Objects.requireNonNull(bytes, "bytes cannot be null");
        if (bytes.length < 28) {
            throw new IOException("Truncated ESDX header (" + bytes.length + " bytes)");
        }
        for (int i = 0; i < 4; i++) {
            if (bytes[i] != EsdxFormat.ESDX_MAGIC[i]) {
                throw new IOException("Invalid ESDX magic header");
            }
        }
        ByteBuffer buf = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN);
        buf.position(4);
        int formatVersion = buf.getInt();
        if (formatVersion != EsdxFormat.FORMAT_VERSION) {
            throw new IOException("Unsupported ESDX formatVersion: " + formatVersion);
        }
        int analyzerVersion = buf.getInt();
        int gainOrdinal = Byte.toUnsignedInt(buf.get());
        ClientSoundMirror.GainModel[] models = ClientSoundMirror.GainModel.values();
        if (gainOrdinal >= models.length) {
            throw new IOException("Unknown GainModel ordinal: " + gainOrdinal);
        }
        ClientSoundMirror.GainModel gainModel = models[gainOrdinal];
        buf.get();
        buf.get();
        buf.get();

        String mcVersion = readUtf8Short(buf, bytes.length);
        String assetIndexId = readUtf8Short(buf, bytes.length);
        String assetIndexSha1 = readUtf8Short(buf, bytes.length);
        if (buf.remaining() < 4) {
            throw new IOException("Truncated ESDX section count");
        }
        int sectionCount = buf.getInt();
        if (sectionCount < 5 || sectionCount > 32 || buf.remaining() < sectionCount * 20) {
            throw new IOException("Invalid ESDX section directory");
        }

        ByteBuffer strs = null;
        ByteBuffer evnt = null;
        ByteBuffer leaf = null;
        ByteBuffer wave = null;
        ByteBuffer desc = null;

        for (int i = 0; i < sectionCount; i++) {
            int tag = buf.getInt();
            long offset = buf.getLong();
            int length = buf.getInt();
            int expectedCrc = buf.getInt();
            if (offset < 0 || length < 0 || offset + length > bytes.length) {
                throw new IOException("Invalid ESDX section bounds for tag 0x" + Integer.toHexString(tag));
            }
            CRC32 crc = new CRC32();
            crc.update(bytes, (int) offset, length);
            int actualCrc = (int) crc.getValue();
            if (actualCrc != expectedCrc) {
                throw new IOException("CRC32 mismatch in ESDX section 0x" + Integer.toHexString(tag));
            }
            ByteBuffer sec = ByteBuffer.wrap(bytes, (int) offset, length).slice().order(ByteOrder.LITTLE_ENDIAN);
            switch (tag) {
                case EsdxFormat.TAG_STRS -> strs = sec;
                case EsdxFormat.TAG_EVNT -> evnt = sec;
                case EsdxFormat.TAG_LEAF -> leaf = sec;
                case EsdxFormat.TAG_WAVE -> wave = sec;
                case EsdxFormat.TAG_DESC -> desc = sec;
                default -> {
                    // Forward-compatible: ignore unknown optional sections whose CRC32 passed
                }
            }
        }
        if (strs == null || evnt == null || leaf == null || wave == null || desc == null) {
            throw new IOException("ESDX missing one or more required sections");
        }

        String[] eventKeys = decodeStrs(strs);

        int evCount = readCount(evnt, eventKeys.length, "EVNT");
        int[] eventFirstLeaf = readIntArray(evnt, evCount);
        int[] eventLeafCount = readIntArray(evnt, evCount);
        int[] eventTotalWeight = readIntArray(evnt, evCount);
        byte[] eventFlags = readByteArray(evnt, evCount);

        int lfCount = readCount(leaf, -1, "LEAF");
        int[] leafEventId = readIntArray(leaf, lfCount);
        int[] leafWaveId = readIntArray(leaf, lfCount);
        float[] leafVolume = readFloatArray(leaf, lfCount);
        float[] leafPitch = readFloatArray(leaf, lfCount);
        int[] leafAttenuation = readIntArray(leaf, lfCount);
        int[] leafSeedAttempt = readIntArray(leaf, lfCount);
        byte[] leafFlags = readByteArray(leaf, lfCount);

        int wvCount = readCount(wave, -1, "WAVE");
        byte[] waveSha1 = readByteArray(wave, wvCount * EsdxFormat.SHA1_BYTES);
        long[] waveBankOff = readLongArray(wave, wvCount);
        int[] waveBankLen = readIntArray(wave, wvCount);
        int[] waveSampleRate = readIntArray(wave, wvCount);
        byte[] waveChannels = readByteArray(wave, wvCount);
        int[] waveFrames = readIntArray(wave, wvCount);
        float[] wavePeak = readFloatArray(wave, wvCount);
        float[] waveRmsDb = readFloatArray(wave, wvCount);
        byte[] waveFlags = readByteArray(wave, wvCount);

        int dsCount = readCount(desc, wvCount, "DESC");
        byte[] descPitchInvariant = readByteArray(desc, dsCount * EsdxFormat.PITCH_INVARIANT_BYTES);
        float[] descLogCentroid = readFloatArray(desc, dsCount);
        float[] descLogF0 = readFloatArray(desc, dsCount);
        float[] descDurationMs = readFloatArray(desc, dsCount);
        float[] descAttackMs = readFloatArray(desc, dsCount);
        float[] descT20Ms = readFloatArray(desc, dsCount);
        byte[] descSpectrum64 = readByteArray(desc, dsCount * EsdxFormat.SPECTRUM_BINS);
        byte[] descHeadEnv256 = readByteArray(desc, dsCount * EsdxFormat.HEAD_ENV_BYTES);
        byte[] descFullEnv32 = readByteArray(desc, dsCount * EsdxFormat.FULL_ENV_POINTS);

        String sha256 = EsdxWriter.sha256Hex(bytes);
        return new EsdxIndex(
                mcVersion, assetIndexId, assetIndexSha1, analyzerVersion, gainModel, sha256,
                eventKeys, eventFirstLeaf, eventLeafCount, eventTotalWeight, eventFlags,
                leafEventId, leafWaveId, leafVolume, leafPitch, leafAttenuation, leafSeedAttempt, leafFlags,
                waveSha1, waveBankOff, waveBankLen, waveSampleRate, waveChannels, waveFrames, wavePeak, waveRmsDb, waveFlags,
                descPitchInvariant, descLogCentroid, descLogF0, descDurationMs, descAttackMs, descT20Ms,
                descSpectrum64, descHeadEnv256, descFullEnv32
        );
    }

    private static String[] decodeStrs(ByteBuffer buf) throws IOException {
        if (buf.remaining() < 4) {
            throw new IOException("Truncated STRS section");
        }
        int count = buf.getInt();
        if (count < 0 || buf.remaining() < (long) (count + 1) * 4L) {
            throw new IOException("Invalid STRS count: " + count);
        }
        int[] offsets = readIntArray(buf, count + 1);
        byte[] blob = new byte[buf.remaining()];
        buf.get(blob);
        String[] keys = new String[count];
        for (int i = 0; i < count; i++) {
            int s = offsets[i];
            int e = offsets[i + 1];
            if (s < 0 || e < s || e > blob.length) {
                throw new IOException("Invalid STRS offset range at " + i);
            }
            keys[i] = new String(blob, s, e - s, StandardCharsets.UTF_8);
        }
        return keys;
    }

    private static String readUtf8Short(ByteBuffer buf, int totalLen) throws IOException {
        if (buf.remaining() < 2) {
            throw new IOException("Truncated ESDX string header");
        }
        int len = Short.toUnsignedInt(buf.getShort());
        if (len > buf.remaining() || len > totalLen) {
            throw new IOException("Invalid ESDX string length: " + len);
        }
        byte[] str = new byte[len];
        buf.get(str);
        return new String(str, StandardCharsets.UTF_8);
    }

    private static int readCount(ByteBuffer buf, int expected, String name) throws IOException {
        if (buf.remaining() < 4) {
            throw new IOException("Truncated " + name + " section");
        }
        int count = buf.getInt();
        if (count < 0 || (expected >= 0 && count != expected)) {
            throw new IOException("Invalid " + name + " count: " + count);
        }
        return count;
    }

    private static int[] readIntArray(ByteBuffer buf, int count) throws IOException {
        if (buf.remaining() < (long) count * Integer.BYTES) {
            throw new IOException("Truncated int array");
        }
        int[] out = new int[count];
        for (int i = 0; i < count; i++) {
            out[i] = buf.getInt();
        }
        return out;
    }

    private static long[] readLongArray(ByteBuffer buf, int count) throws IOException {
        if (buf.remaining() < (long) count * Long.BYTES) {
            throw new IOException("Truncated long array");
        }
        long[] out = new long[count];
        for (int i = 0; i < count; i++) {
            out[i] = buf.getLong();
        }
        return out;
    }

    private static float[] readFloatArray(ByteBuffer buf, int count) throws IOException {
        if (buf.remaining() < (long) count * Float.BYTES) {
            throw new IOException("Truncated float array");
        }
        float[] out = new float[count];
        for (int i = 0; i < count; i++) {
            out[i] = buf.getFloat();
        }
        return out;
    }

    private static byte[] readByteArray(ByteBuffer buf, int count) throws IOException {
        if (buf.remaining() < count) {
            throw new IOException("Truncated byte array");
        }
        byte[] out = new byte[count];
        buf.get(out);
        return Arrays.copyOf(out, out.length);
    }
}
