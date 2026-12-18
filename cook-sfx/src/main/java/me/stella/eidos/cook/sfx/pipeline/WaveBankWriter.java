package me.stella.eidos.cook.sfx.pipeline;

import me.stella.eidos.cook.sfx.assets.MojangAssetFetcher;
import me.stella.eidos.effects.sfx.dictionary.EsdxFormat;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Writes optional contiguous {@code vanilla.eswb} wave banks matching {@link EsdxFormat} offsets.
 */
public final class WaveBankWriter {

    private WaveBankWriter() {
    }

    /**
     * Atomically writes all {@code sortedWaves} Ogg payloads to {@code target} and returns the written byte size.
     */
    public static long write(Path target,
                             List<String> sortedWaves,
                             Map<String, byte[]> waveRawBytes,
                             long expectedBankBytes) throws IOException {
        Objects.requireNonNull(target, "target cannot be null");
        Objects.requireNonNull(sortedWaves, "sortedWaves cannot be null");
        Objects.requireNonNull(waveRawBytes, "waveRawBytes cannot be null");

        ByteArrayOutputStream eswb = new ByteArrayOutputStream(
                (int) Math.min(Integer.MAX_VALUE - 64, expectedBankBytes));
        ByteBuffer hdr = ByteBuffer.allocate(EsdxFormat.ESWB_HEADER_BYTES).order(ByteOrder.LITTLE_ENDIAN);
        hdr.put(EsdxFormat.ESWB_MAGIC);
        hdr.putInt(EsdxFormat.ESWB_VERSION);
        hdr.putInt(sortedWaves.size());
        hdr.putInt(0);
        hdr.putLong(expectedBankBytes);
        hdr.putLong(0L);
        eswb.write(hdr.array());
        for (String sha : sortedWaves) {
            eswb.write(waveRawBytes.get(sha));
        }
        byte[] bytes = eswb.toByteArray();
        MojangAssetFetcher.writeAtomic(target, bytes);
        return bytes.length;
    }
}
