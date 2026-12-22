package me.stella.eidos.effects.sfx.runtime;

import me.stella.eidos.effects.sfx.SfxId;
import me.stella.eidos.effects.sfx.codec.AudioFileDecoder;
import me.stella.eidos.effects.sfx.dsp.CompiledSfx;
import me.stella.eidos.effects.sfx.dsp.SfxInstrumentPalette;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.Nullable;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.FileTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicLong;
import java.util.logging.Level;
import java.util.logging.Logger;
import java.util.stream.Stream;
import java.util.zip.CRC32;
import java.util.zip.DataFormatException;
import java.util.zip.Deflater;
import java.util.zip.Inflater;

/**
 * Engine-only content-addressed disk cache storing compiled SFX sequences in a compact, compressed,
 * CRC-checked binary format ({@code .esfx}).
 * <p>
 * Cache keys hash source bytes, analyzer version, DSP options, and dictionary state while intentionally
 * excluding {@link SfxId} so identical audio bytes are compiled once and re-bound to any requested id on load.
 */
@ApiStatus.Internal
public final class CompiledSfxCache {

    public static final int FORMAT_VERSION = 1;
    public static final String FILE_EXTENSION = ".esfx";
    private static final int HEADER_BYTES = 16;
    private static final int MAX_UNCOMPRESSED_BYTES = 16 * 1024 * 1024;
    private static final int FLAG_BANK_COMPLETE = 1;

    private static final byte MAGIC_0 = 'E';
    private static final byte MAGIC_1 = 'S';
    private static final byte MAGIC_2 = 'F';
    private static final byte MAGIC_3 = 'X';

    private final @Nullable Path cacheDirectory;
    private final boolean enabled;
    private final int maxEntries;
    private final long maxBytes;
    private final Logger logger;
    private final AtomicLong tmpNonce = new AtomicLong();
    private final AtomicLong hits = new AtomicLong();
    private final AtomicLong misses = new AtomicLong();
    private final AtomicLong writes = new AtomicLong();
    private final AtomicLong evictions = new AtomicLong();
    private final Object pruneLock = new Object();

    public CompiledSfxCache(@Nullable Path cacheDirectory,
                            boolean enabled,
                            int maxEntries,
                            long maxBytes,
                            Logger logger) {
        this.cacheDirectory = cacheDirectory == null ? null : cacheDirectory.toAbsolutePath().normalize();
        this.enabled = enabled && this.cacheDirectory != null;
        this.maxEntries = Math.max(1, maxEntries);
        this.maxBytes = Math.max(1L, maxBytes);
        this.logger = Objects.requireNonNull(logger, "logger cannot be null");
    }

    /**
     * Computes a deterministic content-addressed cache key independent of {@link SfxId}.
     *
     * @param audioState which vanilla recordings the compiler can use, from {@code WaveBankStore.audioState()};
     *                   empty without a dictionary
     */
    public static String computeKey(String sourceSha256,
                                    long optionsHash,
                                    @Nullable String dictionarySha256,
                                    String audioState) {
        Objects.requireNonNull(sourceSha256, "sourceSha256 cannot be null");
        Objects.requireNonNull(audioState, "audioState cannot be null");
        String dictPart = dictionarySha256 == null ? "" : dictionarySha256;
        String material = FORMAT_VERSION
                + "|" + CompiledSfx.ANALYZER_VERSION
                + "|" + sourceSha256
                + "|" + optionsHash
                + "|" + dictPart
                + "|" + audioState;
        return AudioFileDecoder.sha256Hex(material.getBytes(StandardCharsets.UTF_8)).substring(0, 32);
    }

    public @Nullable Path cacheDirectory() {
        return cacheDirectory;
    }

    public boolean isEnabled() {
        return enabled;
    }

    public long hits() {
        return hits.get();
    }

    public long misses() {
        return misses.get();
    }

    public long writes() {
        return writes.get();
    }

    public long evictions() {
        return evictions.get();
    }

    /**
     * Looks up and hydrates a cached sequence bound to {@code targetId}, or returns {@code null} on miss,
     * corruption, or version mismatch.
     */
    public @Nullable CompiledSfx get(String cacheKey, SfxId targetId, SfxInstrumentPalette palette) {
        Objects.requireNonNull(cacheKey, "cacheKey cannot be null");
        Objects.requireNonNull(targetId, "targetId cannot be null");
        Objects.requireNonNull(palette, "palette cannot be null");
        if (!enabled || cacheDirectory == null) {
            return null;
        }
        Path file = entryPath(cacheKey);
        if (!Files.isRegularFile(file)) {
            misses.incrementAndGet();
            return null;
        }
        try {
            byte[] encoded = Files.readAllBytes(file);
            CompiledSfx compiled = decode(encoded, targetId, palette);
            if (compiled.analyzerVersion() != CompiledSfx.ANALYZER_VERSION) {
                deleteQuietly(file);
                misses.incrementAndGet();
                return null;
            }
            touchQuietly(file);
            hits.incrementAndGet();
            return compiled;
        } catch (IOException | RuntimeException ex) {
            logger.log(Level.FINE, "[Eidos] Dropping corrupt SFX cache entry " + file.getFileName() + ": " + ex.getMessage());
            deleteQuietly(file);
            misses.incrementAndGet();
            return null;
        }
    }

    /**
     * Compresses and atomically writes {@code compiled} under {@code cacheKey}, then prunes oldest entries if
     * cache limits are exceeded.
     */
    public void put(String cacheKey, CompiledSfx compiled) {
        Objects.requireNonNull(cacheKey, "cacheKey cannot be null");
        Objects.requireNonNull(compiled, "compiled cannot be null");
        if (!enabled || cacheDirectory == null) {
            return;
        }
        Path tmp = null;
        try {
            Files.createDirectories(cacheDirectory);
            byte[] encoded = encode(compiled);
            Path target = entryPath(cacheKey);
            tmp = cacheDirectory.resolve(cacheKey + FILE_EXTENSION + "." + tmpNonce.incrementAndGet() + ".tmp");
            Files.write(tmp, encoded);
            moveAtomically(tmp, target);
            tmp = null;
            writes.incrementAndGet();
            pruneIfNeeded();
        } catch (IOException | RuntimeException ex) {
            logger.log(Level.FINE, "[Eidos] Failed to write SFX cache entry for " + compiled.id() + ": " + ex.getMessage());
        } finally {
            if (tmp != null) {
                deleteQuietly(tmp);
            }
        }
    }

    /** Encodes {@code compiled} into the compressed {@code .esfx} binary representation. */
    static byte[] encode(CompiledSfx compiled) throws IOException {
        byte[] payload = encodePayload(compiled);
        if (payload.length > MAX_UNCOMPRESSED_BYTES) {
            throw new IOException("SFX payload exceeds cache limit (" + payload.length + " bytes)");
        }
        CRC32 crc = new CRC32();
        crc.update(payload);
        byte[] compressed = deflate(payload);

        ByteArrayOutputStream out = new ByteArrayOutputStream(HEADER_BYTES + compressed.length);
        DataOutputStream dos = new DataOutputStream(out);
        dos.writeByte(MAGIC_0);
        dos.writeByte(MAGIC_1);
        dos.writeByte(MAGIC_2);
        dos.writeByte(MAGIC_3);
        dos.writeShort(FORMAT_VERSION);
        dos.writeShort(compiled.bankComplete() ? FLAG_BANK_COMPLETE : 0);
        dos.writeInt(payload.length);
        dos.writeInt((int) crc.getValue());
        dos.write(compressed);
        dos.flush();
        return out.toByteArray();
    }

    /** Decodes and validates an {@code .esfx} byte array into a {@link CompiledSfx} bound to {@code targetId}. */
    static CompiledSfx decode(byte[] encoded, SfxId targetId, SfxInstrumentPalette palette) throws IOException {
        if (encoded.length < HEADER_BYTES) {
            throw new IOException("Truncated ESFX header");
        }
        DataInputStream header = new DataInputStream(new ByteArrayInputStream(encoded, 0, HEADER_BYTES));
        if (header.readByte() != MAGIC_0 || header.readByte() != MAGIC_1
                || header.readByte() != MAGIC_2 || header.readByte() != MAGIC_3) {
            throw new IOException("Invalid ESFX magic");
        }
        int version = header.readUnsignedShort();
        if (version != FORMAT_VERSION) {
            throw new IOException("Unsupported ESFX format version: " + version);
        }
        int flags = header.readUnsignedShort();
        boolean bankComplete = (flags & FLAG_BANK_COMPLETE) != 0;
        int expectedLength = header.readInt();
        if (expectedLength < 0 || expectedLength > MAX_UNCOMPRESSED_BYTES) {
            throw new IOException("Invalid ESFX payload length: " + expectedLength);
        }
        long expectedCrc = Integer.toUnsignedLong(header.readInt());

        byte[] payload = inflate(encoded, HEADER_BYTES, encoded.length - HEADER_BYTES, expectedLength);
        CRC32 crc = new CRC32();
        crc.update(payload);
        if (crc.getValue() != expectedCrc) {
            throw new IOException("ESFX CRC-32 mismatch");
        }
        return decodePayload(payload, targetId, palette, bankComplete);
    }

    private static byte[] encodePayload(CompiledSfx compiled) throws IOException {
        int tickCount = compiled.tickCount();
        int voiceCount = compiled.voiceCount();

        // Build deduplicated string table for sound keys
        Map<String, Integer> keyToIndex = new LinkedHashMap<>();
        List<String> keyTable = new ArrayList<>();
        int[] soundKeyIndices = new int[voiceCount];
        for (int i = 0; i < voiceCount; i++) {
            String key = compiled.soundKey(i);
            Integer idx = keyToIndex.get(key);
            if (idx == null) {
                idx = keyTable.size();
                keyToIndex.put(key, idx);
                keyTable.add(key);
            }
            soundKeyIndices[i] = idx;
        }

        ByteArrayOutputStream out = new ByteArrayOutputStream(64 + voiceCount * 32);
        DataOutputStream dos = new DataOutputStream(out);
        writeVarLong(dos, compiled.durationMillis());
        writeVarInt(dos, tickCount);
        writeVarInt(dos, voiceCount);
        dos.writeFloat(compiled.loudnessOffsetDb());
        writeVarInt(dos, compiled.analyzerVersion());
        dos.writeLong(compiled.optionsHash());
        dos.writeUTF(compiled.sourceSha256());
        dos.writeUTF(compiled.dictionarySha256());

        writeVarInt(dos, keyTable.size());
        for (String key : keyTable) {
            dos.writeUTF(key);
        }

        for (int t = 0; t < tickCount; t++) {
            int delta = compiled.tickEnd(t) - compiled.tickStart(t);
            writeVarInt(dos, delta);
        }

        for (int i = 0; i < voiceCount; i++) {
            dos.writeByte(compiled.instrument(i).index());
        }
        for (int i = 0; i < voiceCount; i++) {
            writeZigZagVarInt(dos, compiled.variantId(i));
        }
        for (int i = 0; i < voiceCount; i++) {
            writeVarInt(dos, soundKeyIndices[i]);
        }
        for (int i = 0; i < voiceCount; i++) {
            writeVarInt(dos, compiled.attenuationDistance(i));
        }
        for (int i = 0; i < voiceCount; i++) {
            writeVarInt(dos, compiled.sourceDurationMillis(i));
        }
        for (int i = 0; i < voiceCount; i++) {
            dos.writeFloat(compiled.soundPitchMultiplier(i));
        }
        for (int i = 0; i < voiceCount; i++) {
            dos.writeFloat(compiled.soundVolumeMultiplier(i));
        }
        for (int i = 0; i < voiceCount; i++) {
            dos.writeFloat(compiled.baseFreqHz(i));
        }
        for (int i = 0; i < voiceCount; i++) {
            dos.writeFloat(compiled.pitch(i));
        }
        for (int i = 0; i < voiceCount; i++) {
            dos.writeFloat(compiled.volume(i));
        }
        for (int i = 0; i < voiceCount; i++) {
            dos.writeByte(compiled.salience(i));
        }
        for (int i = 0; i < voiceCount; i++) {
            dos.writeFloat(compiled.brightness(i));
        }
        for (int i = 0; i < voiceCount; i++) {
            dos.writeLong(compiled.seed(i));
        }
        dos.flush();
        return out.toByteArray();
    }

    private static CompiledSfx decodePayload(byte[] payload,
                                             SfxId targetId,
                                             SfxInstrumentPalette palette,
                                             boolean bankComplete) throws IOException {
        DataInputStream dis = new DataInputStream(new ByteArrayInputStream(payload));
        long durationMillis = readVarLong(dis);
        int tickCount = readVarInt(dis);
        int voiceCount = readVarInt(dis);
        if (tickCount < 0 || voiceCount < 0 || tickCount > 100_000 || voiceCount > 250_000) {
            throw new IOException("ESFX dimensions out of bounds: ticks=" + tickCount + " voices=" + voiceCount);
        }
        float loudnessOffsetDb = dis.readFloat();
        int analyzerVersion = readVarInt(dis);
        long optionsHash = dis.readLong();
        String sourceSha256 = dis.readUTF();
        String dictionarySha256 = dis.readUTF();

        int keyCount = readVarInt(dis);
        if (keyCount < 0 || keyCount > 100_000) {
            throw new IOException("ESFX key table size out of bounds: " + keyCount);
        }
        String[] keyTable = new String[keyCount];
        for (int i = 0; i < keyCount; i++) {
            keyTable[i] = dis.readUTF();
        }

        int[] tickOffsets = new int[tickCount + 1];
        int runningOffset = 0;
        for (int t = 0; t < tickCount; t++) {
            int delta = readVarInt(dis);
            if (delta < 0 || delta > voiceCount - runningOffset) {
                throw new IOException("Invalid ESFX tick offset delta at tick " + t);
            }
            runningOffset += delta;
            tickOffsets[t + 1] = runningOffset;
        }
        if (runningOffset != voiceCount) {
            throw new IOException("ESFX tick offset sum mismatch: " + runningOffset + " != " + voiceCount);
        }

        byte[] instrumentIndices = new byte[voiceCount];
        dis.readFully(instrumentIndices);

        int[] variantIds = new int[voiceCount];
        for (int i = 0; i < voiceCount; i++) {
            variantIds[i] = readZigZagVarInt(dis);
        }
        String[] soundKeys = new String[voiceCount];
        for (int i = 0; i < voiceCount; i++) {
            int idx = readVarInt(dis);
            if (idx < 0 || idx >= keyCount) {
                throw new IOException("ESFX sound key index out of bounds: " + idx);
            }
            soundKeys[i] = keyTable[idx];
        }
        int[] attenuationDistances = new int[voiceCount];
        for (int i = 0; i < voiceCount; i++) {
            attenuationDistances[i] = readVarInt(dis);
        }
        int[] sourceDurationMillis = new int[voiceCount];
        for (int i = 0; i < voiceCount; i++) {
            sourceDurationMillis[i] = readVarInt(dis);
        }
        float[] soundPitchMultipliers = readFloatArray(dis, voiceCount);
        float[] soundVolumeMultipliers = readFloatArray(dis, voiceCount);
        float[] baseFreqsHz = readFloatArray(dis, voiceCount);
        float[] pitches = readFloatArray(dis, voiceCount);
        float[] volumes = readFloatArray(dis, voiceCount);
        byte[] salience = new byte[voiceCount];
        dis.readFully(salience);
        float[] brightness = readFloatArray(dis, voiceCount);
        long[] seeds = new long[voiceCount];
        for (int i = 0; i < voiceCount; i++) {
            seeds[i] = dis.readLong();
        }

        return new CompiledSfx(
                targetId,
                durationMillis,
                tickCount,
                loudnessOffsetDb,
                sourceSha256,
                analyzerVersion,
                optionsHash,
                palette,
                dictionarySha256,
                bankComplete,
                tickOffsets,
                instrumentIndices,
                variantIds,
                soundKeys,
                attenuationDistances,
                sourceDurationMillis,
                soundPitchMultipliers,
                soundVolumeMultipliers,
                baseFreqsHz,
                pitches,
                volumes,
                salience,
                brightness,
                seeds
        );
    }

    private static float[] readFloatArray(DataInputStream dis, int count) throws IOException {
        float[] arr = new float[count];
        for (int i = 0; i < count; i++) {
            arr[i] = dis.readFloat();
        }
        return arr;
    }

    private static byte[] deflate(byte[] input) {
        Deflater deflater = new Deflater(Deflater.DEFAULT_COMPRESSION);
        try {
            deflater.setInput(input);
            deflater.finish();
            ByteArrayOutputStream out = new ByteArrayOutputStream(Math.max(32, input.length / 2));
            byte[] buf = new byte[4096];
            while (!deflater.finished()) {
                int n = deflater.deflate(buf);
                if (n > 0) {
                    out.write(buf, 0, n);
                }
            }
            return out.toByteArray();
        } finally {
            deflater.end();
        }
    }

    private static byte[] inflate(byte[] input, int offset, int length, int expectedLength) throws IOException {
        Inflater inflater = new Inflater();
        try {
            inflater.setInput(input, offset, length);
            byte[] out = new byte[expectedLength];
            int total = 0;
            while (total < expectedLength && !inflater.finished()) {
                int n = inflater.inflate(out, total, expectedLength - total);
                if (n == 0) {
                    if (inflater.needsInput() || inflater.needsDictionary()) {
                        throw new IOException("Truncated ESFX compressed stream");
                    }
                    break;
                }
                total += n;
            }
            if (total != expectedLength || !inflater.finished()) {
                throw new IOException("Unexpected ESFX inflated size: " + total + " != " + expectedLength);
            }
            return out;
        } catch (DataFormatException ex) {
            throw new IOException("Corrupt ESFX compressed stream", ex);
        } finally {
            inflater.end();
        }
    }

    private static void writeVarInt(DataOutputStream dos, int value) throws IOException {
        int v = value;
        while ((v & ~0x7F) != 0) {
            dos.writeByte((v & 0x7F) | 0x80);
            v >>>= 7;
        }
        dos.writeByte(v);
    }

    private static int readVarInt(DataInputStream dis) throws IOException {
        int shift = 0;
        int result = 0;
        while (shift < 35) {
            int b = dis.read();
            if (b < 0) {
                throw new EOFException("Truncated varint");
            }
            result |= (b & 0x7F) << shift;
            if ((b & 0x80) == 0) {
                return result;
            }
            shift += 7;
        }
        throw new IOException("Varint too long");
    }

    private static void writeZigZagVarInt(DataOutputStream dos, int value) throws IOException {
        writeVarInt(dos, (value << 1) ^ (value >> 31));
    }

    private static int readZigZagVarInt(DataInputStream dis) throws IOException {
        int v = readVarInt(dis);
        return (v >>> 1) ^ -(v & 1);
    }

    private static void writeVarLong(DataOutputStream dos, long value) throws IOException {
        long v = value;
        while ((v & ~0x7FL) != 0L) {
            dos.writeByte((int) ((v & 0x7FL) | 0x80L));
            v >>>= 7;
        }
        dos.writeByte((int) v);
    }

    private static long readVarLong(DataInputStream dis) throws IOException {
        int shift = 0;
        long result = 0L;
        while (shift < 70) {
            int b = dis.read();
            if (b < 0) {
                throw new EOFException("Truncated varlong");
            }
            result |= (long) (b & 0x7F) << shift;
            if ((b & 0x80) == 0) {
                return result;
            }
            shift += 7;
        }
        throw new IOException("Varlong too long");
    }

    private Path entryPath(String cacheKey) {
        return cacheDirectory.resolve(cacheKey + FILE_EXTENSION);
    }

    private void pruneIfNeeded() {
        if (cacheDirectory == null || !Files.isDirectory(cacheDirectory)) {
            return;
        }
        synchronized (pruneLock) {
            record CachedFile(Path path, long size, long lastModifiedMillis) {
            }
            List<CachedFile> files = new ArrayList<>();
            long totalBytes = 0L;
            try (Stream<Path> list = Files.list(cacheDirectory)) {
                for (Path p : list.toList()) {
                    if (!Files.isRegularFile(p) || !p.getFileName().toString().endsWith(FILE_EXTENSION)) {
                        continue;
                    }
                    long size = Files.size(p);
                    long mtime = Files.getLastModifiedTime(p).toMillis();
                    files.add(new CachedFile(p, size, mtime));
                    totalBytes += size;
                }
            } catch (IOException ignored) {
                return;
            }
            if (files.size() <= maxEntries && totalBytes <= maxBytes) {
                return;
            }
            files.sort(Comparator.comparingLong(CachedFile::lastModifiedMillis)
                    .thenComparing(f -> f.path().getFileName().toString()));
            int remainingCount = files.size();
            for (CachedFile cf : files) {
                if (remainingCount <= maxEntries && totalBytes <= maxBytes) {
                    break;
                }
                if (deleteQuietly(cf.path())) {
                    remainingCount--;
                    totalBytes -= cf.size();
                    evictions.incrementAndGet();
                }
            }
        }
    }

    private static void moveAtomically(Path tmp, Path target) throws IOException {
        try {
            Files.move(tmp, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } catch (AtomicMoveNotSupportedException ignored) {
            Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING);
        }
    }

    private static void touchQuietly(Path file) {
        try {
            Files.setLastModifiedTime(file, FileTime.fromMillis(System.currentTimeMillis()));
        } catch (IOException ignored) {
        }
    }

    private static boolean deleteQuietly(Path file) {
        try {
            return Files.deleteIfExists(file);
        } catch (IOException ignored) {
            return false;
        }
    }
}
