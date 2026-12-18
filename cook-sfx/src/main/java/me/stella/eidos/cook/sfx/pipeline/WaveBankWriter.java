package me.stella.eidos.cook.sfx.pipeline;

import me.stella.eidos.effects.sfx.dictionary.EsdxFormat;

import java.io.BufferedOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Streams optional contiguous {@code vanilla.eswb} wave banks matching {@link EsdxFormat} offsets
 * directly to disk via a temporary file and atomic rename.
 */
public final class WaveBankWriter {

    private WaveBankWriter() {
    }

    /**
     * Atomically streams all {@code sortedWaves} Ogg payloads to {@code target} and returns the written byte size.
     */
    public static long write(Path target,
                             List<String> sortedWaves,
                             Map<String, byte[]> waveRawBytes,
                             long expectedBankBytes) throws IOException {
        Objects.requireNonNull(target, "target cannot be null");
        Objects.requireNonNull(sortedWaves, "sortedWaves cannot be null");
        Objects.requireNonNull(waveRawBytes, "waveRawBytes cannot be null");

        Path parent = target.toAbsolutePath().getParent();
        if (parent != null) {
            Files.createDirectories(parent);
        }
        Path tmp = target.resolveSibling(target.getFileName().toString() + ".tmp");
        long written = 0L;
        try {
            ByteBuffer hdr = ByteBuffer.allocate(EsdxFormat.ESWB_HEADER_BYTES).order(ByteOrder.LITTLE_ENDIAN);
            hdr.put(EsdxFormat.ESWB_MAGIC);
            hdr.putInt(EsdxFormat.ESWB_VERSION);
            hdr.putInt(sortedWaves.size());
            hdr.putInt(0);
            hdr.putLong(expectedBankBytes);
            hdr.putLong(0L);

            try (OutputStream out = new BufferedOutputStream(Files.newOutputStream(tmp), 64 * 1024)) {
                byte[] headerBytes = hdr.array();
                out.write(headerBytes);
                written += headerBytes.length;
                for (String sha : sortedWaves) {
                    byte[] raw = waveRawBytes.get(sha);
                    if (raw == null) {
                        throw new IOException("Missing wave payload for SHA-1 " + sha);
                    }
                    out.write(raw);
                    written += raw.length;
                }
                out.flush();
            }
            if (written != expectedBankBytes) {
                throw new IOException("Written ESWB size " + written + " != expected " + expectedBankBytes);
            }
            try {
                Files.move(tmp, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } catch (AtomicMoveNotSupportedException ignored) {
                Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING);
            }
            return written;
        } finally {
            Files.deleteIfExists(tmp);
        }
    }
}
