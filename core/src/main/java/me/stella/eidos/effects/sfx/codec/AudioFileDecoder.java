package me.stella.eidos.effects.sfx.codec;

import org.jetbrains.annotations.ApiStatus;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.Locale;
import java.util.Objects;
import java.util.concurrent.CancellationException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BooleanSupplier;
import java.util.logging.Logger;

/**
 * Engine-only multi-format audio decoder supporting WAV (PCM 8/16/24/32-bit and IEEE float), MP3
 * (via JLayer), and Ogg Vorbis (via JOrbis), probed by magic bytes rather than trusting extensions.
 */
@ApiStatus.Internal
public final class AudioFileDecoder {

    public enum Format {
        WAV,
        MP3,
        OGG_VORBIS
    }

    private static final AtomicBoolean WARNED_MISSING_MP3 = new AtomicBoolean(false);
    private static final AtomicBoolean WARNED_MISSING_OGG = new AtomicBoolean(false);

    private AudioFileDecoder() {
    }

    /** @return {@code true} if {@code path} has a supported extension ({@code .wav}, {@code .mp3}, {@code .ogg}) */
    public static boolean isSupportedFile(Path path) {
        if (path == null || !Files.isRegularFile(path)) {
            return false;
        }
        String name = path.getFileName().toString().toLowerCase(Locale.ROOT);
        return name.endsWith(".wav") || name.endsWith(".mp3") || name.endsWith(".ogg");
    }

    /** Priority rank for resolving filename stem collisions within the same directory (lower wins). */
    public static int extensionPriority(Path path) {
        String name = path.getFileName().toString().toLowerCase(Locale.ROOT);
        if (name.endsWith(".wav")) {
            return 0;
        }
        if (name.endsWith(".ogg")) {
            return 1;
        }
        if (name.endsWith(".mp3")) {
            return 2;
        }
        return 3;
    }

    /** Computes lowercase hex SHA-256 of {@code bytes}. */
    public static String sha256Hex(byte[] bytes) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(md.digest(bytes));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 unavailable", e);
        }
    }

    /**
     * Reads {@code file} up to {@code maxFileBytes} and decodes it to mono {@link PcmAudio} capped at
     * {@code maxDurationMillis}.
     */
    public static PcmAudio decode(Path file,
                                  long maxFileBytes,
                                  long maxDurationMillis,
                                  BooleanSupplier cancelled,
                                  Logger logger) throws IOException {
        Objects.requireNonNull(file, "file cannot be null");
        if (!Files.isRegularFile(file)) {
            throw new IOException("Audio file does not exist: " + file);
        }
        long size = Files.size(file);
        if (size <= 0) {
            throw new IOException("Audio file is empty: " + file.getFileName());
        }
        if (size > maxFileBytes) {
            throw new IOException("Audio file exceeds maxFileBytes (" + size + " > " + maxFileBytes + ")");
        }
        if (cancelled != null && cancelled.getAsBoolean()) {
            throw new CancellationException("Audio decode cancelled");
        }
        byte[] bytes = Files.readAllBytes(file);
        return decodeBytes(bytes, file.getFileName().toString(), maxDurationMillis, cancelled, logger);
    }

    /** Decodes raw audio bytes using magic-byte detection with {@code nameHint} for diagnostics. */
    public static PcmAudio decodeBytes(byte[] bytes,
                                       String nameHint,
                                       long maxDurationMillis,
                                       BooleanSupplier cancelled,
                                       Logger logger) throws IOException {
        Objects.requireNonNull(bytes, "bytes cannot be null");
        if (bytes.length < 12) {
            throw new IOException("Audio input too small (" + bytes.length + " bytes): " + nameHint);
        }
        if (cancelled != null && cancelled.getAsBoolean()) {
            throw new CancellationException("Audio decode cancelled");
        }
        Format format = detectFormat(bytes, nameHint);
        return switch (format) {
            case WAV -> decodeWav(bytes, maxDurationMillis, cancelled);
            case MP3 -> decodeMp3(bytes, maxDurationMillis, cancelled, logger);
            case OGG_VORBIS -> decodeOgg(bytes, maxDurationMillis, cancelled, logger);
        };
    }

    static Format detectFormat(byte[] bytes, String nameHint) throws IOException {
        if (matchesAscii(bytes, 0, "RIFF") && matchesAscii(bytes, 8, "WAVE")) {
            return Format.WAV;
        }
        if (matchesAscii(bytes, 0, "OggS")) {
            return Format.OGG_VORBIS;
        }
        if (matchesAscii(bytes, 0, "ID3") || isMp3Sync(bytes, 0)) {
            return Format.MP3;
        }
        String lower = nameHint == null ? "" : nameHint.toLowerCase(Locale.ROOT);
        if (lower.endsWith(".mp3") && findMp3SyncWithin(bytes, 4096) >= 0) {
            return Format.MP3;
        }
        throw new IOException("Unrecognized audio container header for " + nameHint);
    }

    private static PcmAudio decodeMp3(byte[] bytes,
                                      long maxDurationMillis,
                                      BooleanSupplier cancelled,
                                      Logger logger) throws IOException {
        try {
            Class.forName("javazoom.jl.decoder.Bitstream", false, AudioFileDecoder.class.getClassLoader());
            return Mp3DecoderSupport.decode(bytes, maxDurationMillis, cancelled);
        } catch (ClassNotFoundException | NoClassDefFoundError missing) {
            if (logger != null && WARNED_MISSING_MP3.compareAndSet(false, true)) {
                logger.warning("[Eidos] JLayer MP3 codec is not on the classpath; MP3 files cannot be decoded.");
            }
            throw new IOException("MP3 codec (javazoom:jlayer) is unavailable on this runtime", missing);
        }
    }

    private static PcmAudio decodeOgg(byte[] bytes,
                                      long maxDurationMillis,
                                      BooleanSupplier cancelled,
                                      Logger logger) throws IOException {
        try {
            Class.forName("com.jcraft.jorbis.Info", false, AudioFileDecoder.class.getClassLoader());
            return OggVorbisDecoderSupport.decode(bytes, maxDurationMillis, cancelled);
        } catch (ClassNotFoundException | NoClassDefFoundError missing) {
            if (logger != null && WARNED_MISSING_OGG.compareAndSet(false, true)) {
                logger.warning("[Eidos] JOrbis OGG codec is not on the classpath; OGG files cannot be decoded.");
            }
            throw new IOException("OGG Vorbis codec (org.jcraft:jorbis) is unavailable on this runtime", missing);
        }
    }

    static PcmAudio decodeWav(byte[] data, long maxDurationMillis, BooleanSupplier cancelled) throws IOException {
        ByteBuffer buf = ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN);
        if (!matchesAscii(data, 0, "RIFF") || !matchesAscii(data, 8, "WAVE")) {
            throw new IOException("Invalid RIFF/WAVE header");
        }
        int pos = 12;
        int audioFormat = -1;
        int channels = 0;
        int sampleRate = 0;
        int bitsPerSample = 0;
        int dataOffset = -1;
        int dataLength = 0;

        while (pos + 8 <= data.length) {
            if (cancelled != null && cancelled.getAsBoolean()) {
                throw new CancellationException("WAV decode cancelled");
            }
            String chunkId = new String(data, pos, 4, StandardCharsets.US_ASCII);
            long rawChunkSize = Integer.toUnsignedLong(buf.getInt(pos + 4));
            pos += 8;
            int chunkSize = (int) Math.min(rawChunkSize, Math.max(0, data.length - pos));
            if ("fmt ".equals(chunkId)) {
                if (chunkSize < 16) {
                    throw new IOException("Truncated WAV fmt chunk");
                }
                audioFormat = Short.toUnsignedInt(buf.getShort(pos));
                channels = Short.toUnsignedInt(buf.getShort(pos + 2));
                sampleRate = buf.getInt(pos + 4);
                bitsPerSample = Short.toUnsignedInt(buf.getShort(pos + 14));
                if (audioFormat == 0xFFFE && chunkSize >= 40) {
                    // WAVE_FORMAT_EXTENSIBLE: check SubFormat Data1 (1 = PCM, 3 = IEEE_FLOAT)
                    audioFormat = Short.toUnsignedInt(buf.getShort(pos + 24));
                }
            } else if ("data".equals(chunkId)) {
                dataOffset = pos;
                dataLength = chunkSize;
                if (audioFormat != -1) {
                    break;
                }
            }
            long advance = rawChunkSize + (rawChunkSize & 1L);
            if (advance <= 0 || pos + advance > data.length) {
                break;
            }
            pos += (int) advance;
        }

        if (audioFormat == -1 || dataOffset < 0) {
            throw new IOException("WAV file missing fmt or data chunk");
        }
        if (audioFormat != 1 && audioFormat != 3) {
            throw new IOException("Unsupported WAV format tag " + audioFormat + " (only PCM and IEEE float supported)");
        }
        if (sampleRate < 8000 || sampleRate > 192_000 || channels < 1 || channels > 8) {
            throw new IOException("Unsupported WAV stream parameters: rate=" + sampleRate + ", channels=" + channels);
        }
        if (audioFormat == 1 && bitsPerSample != 8 && bitsPerSample != 16 && bitsPerSample != 24 && bitsPerSample != 32) {
            throw new IOException("Unsupported WAV PCM bit depth: " + bitsPerSample);
        }
        if (audioFormat == 3 && bitsPerSample != 32) {
            throw new IOException("Unsupported WAV float bit depth: " + bitsPerSample);
        }

        int bytesPerSample = bitsPerSample / 8;
        int frameBytes = bytesPerSample * channels;
        if (frameBytes <= 0) {
            throw new IOException("Invalid WAV frame size");
        }
        int totalFrames = dataLength / frameBytes;
        int maxFrames = (int) Math.min(totalFrames, Math.max(1L, (sampleRate * maxDurationMillis) / 1000L));
        if (maxFrames <= 0) {
            return new PcmAudio(new float[0], sampleRate);
        }

        if (channels == 2) {
            float[] left = new float[maxFrames];
            float[] right = new float[maxFrames];
            int cursor = dataOffset;
            for (int i = 0; i < maxFrames; i++) {
                if ((i & 4095) == 0 && cancelled != null && cancelled.getAsBoolean()) {
                    throw new CancellationException("WAV decode cancelled");
                }
                left[i] = readWavSample(data, buf, cursor, audioFormat, bitsPerSample);
                right[i] = readWavSample(data, buf, cursor + bytesPerSample, audioFormat, bitsPerSample);
                cursor += frameBytes;
            }
            return new PcmAudio(PcmNormalizer.downmixStereo(left, right, maxFrames), sampleRate);
        }

        float[] mono = new float[maxFrames];
        int cursor = dataOffset;
        for (int i = 0; i < maxFrames; i++) {
            if ((i & 4095) == 0 && cancelled != null && cancelled.getAsBoolean()) {
                throw new CancellationException("WAV decode cancelled");
            }
            if (channels == 1) {
                mono[i] = readWavSample(data, buf, cursor, audioFormat, bitsPerSample);
            } else {
                double sum = 0.0d;
                for (int c = 0; c < channels; c++) {
                    sum += readWavSample(data, buf, cursor + c * bytesPerSample, audioFormat, bitsPerSample);
                }
                mono[i] = (float) (sum / channels);
            }
            cursor += frameBytes;
        }
        return new PcmAudio(mono, sampleRate);
    }

    private static float readWavSample(byte[] data, ByteBuffer buf, int offset, int formatTag, int bits) {
        if (formatTag == 3) {
            return PcmNormalizer.sanitize(buf.getFloat(offset));
        }
        return switch (bits) {
            case 8 -> ((data[offset] & 0xFF) - 128) / 128.0f;
            case 16 -> buf.getShort(offset) / 32768.0f;
            case 24 -> {
                int v = (data[offset] & 0xFF)
                        | ((data[offset + 1] & 0xFF) << 8)
                        | (data[offset + 2] << 16);
                yield v / 8388608.0f;
            }
            case 32 -> (float) (buf.getInt(offset) / 2147483648.0d);
            default -> 0.0f;
        };
    }

    private static boolean matchesAscii(byte[] data, int offset, String ascii) {
        if (offset < 0 || offset + ascii.length() > data.length) {
            return false;
        }
        for (int i = 0; i < ascii.length(); i++) {
            if (data[offset + i] != (byte) ascii.charAt(i)) {
                return false;
            }
        }
        return true;
    }

    private static boolean isMp3Sync(byte[] data, int offset) {
        return offset + 1 < data.length
                && (data[offset] & 0xFF) == 0xFF
                && (data[offset + 1] & 0xE0) == 0xE0;
    }

    private static int findMp3SyncWithin(byte[] data, int maxOffset) {
        int limit = Math.min(data.length - 2, maxOffset);
        for (int i = 0; i <= limit; i++) {
            if (isMp3Sync(data, i)) {
                return i;
            }
        }
        return -1;
    }
}
