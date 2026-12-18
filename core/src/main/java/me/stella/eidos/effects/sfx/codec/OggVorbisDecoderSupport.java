package me.stella.eidos.effects.sfx.codec;

import com.jcraft.jogg.Packet;
import com.jcraft.jogg.Page;
import com.jcraft.jogg.StreamState;
import com.jcraft.jogg.SyncState;
import com.jcraft.jorbis.Block;
import com.jcraft.jorbis.Comment;
import com.jcraft.jorbis.DspState;
import com.jcraft.jorbis.Info;
import org.jetbrains.annotations.ApiStatus;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.concurrent.CancellationException;
import java.util.function.BooleanSupplier;

/**
 * Isolated Ogg Vorbis decoder helper backed by {@code org.jcraft:jorbis}. Explicitly inspects the first
 * logical identification packet so Ogg Opus or other non-Vorbis Ogg payloads fail cleanly with a clear error.
 */
@ApiStatus.Internal
public final class OggVorbisDecoderSupport {

    private static final int READ_CHUNK_BYTES = 4096;
    private static final int CLIENT_MAX_SAMPLES = 12_000_000;

    private OggVorbisDecoderSupport() {
    }

    /**
     * Decodes raw Ogg Vorbis bytes using Minecraft client quantization ({@code clamp((int)(f * 32767.5f - 0.5f),
     * -32768, 32767)}) and EOS {@code granulepos} trimming while keeping native sample rate and channel count.
     */
    public static ClientDecodedWave decodeClientNative(byte[] data, BooleanSupplier cancelled) throws IOException {
        if (data == null || data.length == 0) {
            throw new IOException("Empty Ogg stream");
        }
        SyncState oy = new SyncState();
        StreamState os = new StreamState();
        Page og = new Page();
        Packet op = new Packet();
        Info vi = new Info();
        Comment vc = new Comment();
        DspState vd = new DspState();
        Block vb = new Block(vd);
        boolean streamInitialized = false;
        boolean dspInitialized = false;

        oy.init();
        vi.init();
        vc.init();

        try {
            int offset = 0;
            if (!feedNextChunk(oy, data, offset)) {
                throw new IOException("Empty Ogg stream");
            }
            offset = Math.min(data.length, READ_CHUNK_BYTES);

            if (oy.pageout(og) != 1) {
                throw new IOException("Input does not appear to be an Ogg bitstream");
            }
            os.init(og.serialno());
            streamInitialized = true;

            if (os.pagein(og) < 0) {
                throw new IOException("Corrupt first Ogg page");
            }
            if (os.packetout(op) != 1) {
                throw new IOException("Missing Ogg identification packet");
            }
            verifyVorbisIdentificationPacket(op);

            if (vi.synthesis_headerin(vc, op) < 0) {
                throw new IOException("Invalid Vorbis identification header");
            }

            int headersRead = 1;
            int safetySpins = 0;
            while (headersRead < 3) {
                if (cancelled != null && cancelled.getAsBoolean()) {
                    throw new CancellationException("OGG decode cancelled");
                }
                if (++safetySpins > 10_000) {
                    throw new IOException("Malformed Ogg Vorbis header (exceeded read budget)");
                }
                int res = oy.pageout(og);
                if (res == 0) {
                    if (offset >= data.length) {
                        throw new IOException("Truncated Ogg Vorbis headers");
                    }
                    int chunk = Math.min(READ_CHUNK_BYTES, data.length - offset);
                    feedChunk(oy, data, offset, chunk);
                    offset += chunk;
                    continue;
                }
                if (res == 1) {
                    os.pagein(og);
                    while (headersRead < 3) {
                        int pktRes = os.packetout(op);
                        if (pktRes == 0) {
                            break;
                        }
                        if (pktRes == -1 || vi.synthesis_headerin(vc, op) < 0) {
                            throw new IOException("Corrupt Vorbis secondary header");
                        }
                        headersRead++;
                    }
                }
            }

            int sampleRate = vi.rate;
            int channels = vi.channels;
            if (sampleRate < 8000 || sampleRate > 192_000 || channels < 1 || channels > 8) {
                throw new IOException("Unsupported Vorbis format: rate=" + sampleRate + ", channels=" + channels);
            }

            vd.synthesis_init(vi);
            vb.init(vd);
            dspInitialized = true;

            short[] pcm16 = new short[16384];
            int count = 0;
            long eosGranulePos = -1L;
            float[][][] pcmOut = new float[1][][];
            int[] indexOut = new int[channels];

            boolean eos = false;
            int loopsWithoutOutput = 0;
            while (!eos && count < CLIENT_MAX_SAMPLES) {
                if (cancelled != null && cancelled.getAsBoolean()) {
                    throw new CancellationException("OGG decode cancelled");
                }
                int res = oy.pageout(og);
                if (res == 0) {
                    if (offset >= data.length) {
                        break;
                    }
                    int chunk = Math.min(READ_CHUNK_BYTES, data.length - offset);
                    feedChunk(oy, data, offset, chunk);
                    offset += chunk;
                    continue;
                }
                if (res == -1) {
                    if (++loopsWithoutOutput > 512) {
                        throw new IOException("Corrupt Ogg stream (too many out-of-sync pages)");
                    }
                    continue;
                }
                loopsWithoutOutput = 0;
                if (og.eos() != 0) {
                    long gp = og.granulepos();
                    if (gp > 0L) {
                        eosGranulePos = gp;
                    }
                    eos = true;
                }
                os.pagein(og);
                while (count < CLIENT_MAX_SAMPLES) {
                    int pktRes = os.packetout(op);
                    if (pktRes == 0) {
                        break;
                    }
                    if (pktRes == -1) {
                        continue;
                    }
                    if (vb.synthesis(op) == 0) {
                        vd.synthesis_blockin(vb);
                    }
                    int available;
                    while ((available = vd.synthesis_pcmout(pcmOut, indexOut)) > 0 && count < CLIENT_MAX_SAMPLES) {
                        int take = Math.min(available, CLIENT_MAX_SAMPLES - count);
                        if (count + take > pcm16.length) {
                            int newCap = Math.min(CLIENT_MAX_SAMPLES, Math.max(pcm16.length * 2, count + take));
                            pcm16 = Arrays.copyOf(pcm16, Math.max(newCap, count + take));
                        }
                        float[][] chData = pcmOut[0];
                        if (channels == 1) {
                            float[] ch0 = chData[0];
                            int i0 = indexOut[0];
                            for (int i = 0; i < take; i++) {
                                pcm16[count++] = quantizeClientInt16(ch0[i0 + i]);
                            }
                        } else if (channels == 2) {
                            float[] ch0 = chData[0];
                            float[] ch1 = chData[1];
                            int i0 = indexOut[0];
                            int i1 = indexOut[1];
                            for (int i = 0; i < take; i++) {
                                float mono = 0.5f * (sanitizeFloat(ch0[i0 + i]) + sanitizeFloat(ch1[i1 + i]));
                                pcm16[count++] = quantizeClientInt16(mono);
                            }
                        } else {
                            for (int i = 0; i < take; i++) {
                                double sum = 0.0d;
                                for (int c = 0; c < channels; c++) {
                                    sum += sanitizeFloat(chData[c][indexOut[c] + i]);
                                }
                                pcm16[count++] = quantizeClientInt16((float) (sum / channels));
                            }
                        }
                        vd.synthesis_read(available);
                    }
                }
            }

            if (eosGranulePos > 0L && eosGranulePos < count) {
                count = (int) eosGranulePos;
            }
            if (count == 0) {
                throw new IOException("Ogg Vorbis stream contains no audio samples");
            }
            short[] trimmed = pcm16.length == count ? pcm16 : Arrays.copyOf(pcm16, count);
            return new ClientDecodedWave(trimmed, sampleRate, channels, count);
        } finally {
            if (dspInitialized) {
                vb.clear();
                vd.clear();
            }
            if (streamInitialized) {
                os.clear();
            }
            vi.clear();
            oy.clear();
        }
    }

    private static float sanitizeFloat(float f) {
        return Float.isFinite(f) ? f : 0.0f;
    }

    static short quantizeClientInt16(float sample) {
        float clean = Float.isFinite(sample) ? sample : 0.0f;
        int q = (int) (clean * 32767.5f - 0.5f);
        if (q < -32768) {
            return Short.MIN_VALUE;
        }
        if (q > 32767) {
            return Short.MAX_VALUE;
        }
        return (short) q;
    }

    static PcmAudio decode(byte[] data, long maxDurationMillis, BooleanSupplier cancelled) throws IOException {
        SyncState oy = new SyncState();
        StreamState os = new StreamState();
        Page og = new Page();
        Packet op = new Packet();
        Info vi = new Info();
        Comment vc = new Comment();
        DspState vd = new DspState();
        Block vb = new Block(vd);
        boolean streamInitialized = false;
        boolean dspInitialized = false;

        oy.init();
        vi.init();
        vc.init();

        try {
            int offset = 0;
            if (!feedNextChunk(oy, data, offset)) {
                throw new IOException("Empty Ogg stream");
            }
            offset = Math.min(data.length, READ_CHUNK_BYTES);

            if (oy.pageout(og) != 1) {
                throw new IOException("Input does not appear to be an Ogg bitstream");
            }
            os.init(og.serialno());
            streamInitialized = true;

            if (os.pagein(og) < 0) {
                throw new IOException("Corrupt first Ogg page");
            }
            if (os.packetout(op) != 1) {
                throw new IOException("Missing Ogg identification packet");
            }
            verifyVorbisIdentificationPacket(op);

            if (vi.synthesis_headerin(vc, op) < 0) {
                throw new IOException("Invalid Vorbis identification header");
            }

            // Read remaining 2 Vorbis header packets (comment + codebook setup)
            int headersRead = 1;
            int safetySpins = 0;
            while (headersRead < 3) {
                if (cancelled != null && cancelled.getAsBoolean()) {
                    throw new CancellationException("OGG decode cancelled");
                }
                if (++safetySpins > 10_000) {
                    throw new IOException("Malformed Ogg Vorbis header (exceeded read budget)");
                }
                int res = oy.pageout(og);
                if (res == 0) {
                    if (offset >= data.length) {
                        throw new IOException("Truncated Ogg Vorbis headers");
                    }
                    int chunk = Math.min(READ_CHUNK_BYTES, data.length - offset);
                    feedChunk(oy, data, offset, chunk);
                    offset += chunk;
                    continue;
                }
                if (res == 1) {
                    os.pagein(og);
                    while (headersRead < 3) {
                        int pktRes = os.packetout(op);
                        if (pktRes == 0) {
                            break;
                        }
                        if (pktRes == -1 || vi.synthesis_headerin(vc, op) < 0) {
                            throw new IOException("Corrupt Vorbis secondary header");
                        }
                        headersRead++;
                    }
                }
            }

            int sampleRate = vi.rate;
            int channels = vi.channels;
            if (sampleRate < 8000 || sampleRate > 192_000 || channels < 1 || channels > 8) {
                throw new IOException("Unsupported Vorbis format: rate=" + sampleRate + ", channels=" + channels);
            }
            int maxSamples = (int) Math.min(Integer.MAX_VALUE - 4096,
                    Math.max(1L, (sampleRate * maxDurationMillis) / 1000L));

            vd.synthesis_init(vi);
            vb.init(vd);
            dspInitialized = true;

            float[] left = new float[16384];
            float[] right = new float[16384];
            int count = 0;
            float[][][] pcmOut = new float[1][][];
            int[] indexOut = new int[channels];

            boolean eos = false;
            int loopsWithoutOutput = 0;
            while (!eos && count < maxSamples) {
                if (cancelled != null && cancelled.getAsBoolean()) {
                    throw new CancellationException("OGG decode cancelled");
                }
                int res = oy.pageout(og);
                if (res == 0) {
                    if (offset >= data.length) {
                        break;
                    }
                    int chunk = Math.min(READ_CHUNK_BYTES, data.length - offset);
                    feedChunk(oy, data, offset, chunk);
                    offset += chunk;
                    continue;
                }
                if (res == -1) {
                    if (++loopsWithoutOutput > 512) {
                        throw new IOException("Corrupt Ogg stream (too many out-of-sync pages)");
                    }
                    continue;
                }
                loopsWithoutOutput = 0;
                os.pagein(og);
                while (count < maxSamples) {
                    int pktRes = os.packetout(op);
                    if (pktRes == 0) {
                        break;
                    }
                    if (pktRes == -1) {
                        continue;
                    }
                    if (vb.synthesis(op) == 0) {
                        vd.synthesis_blockin(vb);
                    }
                    int available;
                    while ((available = vd.synthesis_pcmout(pcmOut, indexOut)) > 0 && count < maxSamples) {
                        int take = Math.min(available, maxSamples - count);
                        if (count + take > left.length) {
                            int newCap = Math.min(maxSamples, Math.max(left.length * 2, count + take));
                            left = Arrays.copyOf(left, Math.max(newCap, count + take));
                            if (channels >= 2) {
                                right = Arrays.copyOf(right, left.length);
                            }
                        }
                        float[][] chData = pcmOut[0];
                        if (channels == 1) {
                            float[] ch0 = chData[0];
                            int i0 = indexOut[0];
                            for (int i = 0; i < take; i++) {
                                left[count++] = ch0[i0 + i];
                            }
                        } else if (channels == 2) {
                            float[] ch0 = chData[0];
                            float[] ch1 = chData[1];
                            int i0 = indexOut[0];
                            int i1 = indexOut[1];
                            for (int i = 0; i < take; i++) {
                                left[count] = ch0[i0 + i];
                                right[count] = ch1[i1 + i];
                                count++;
                            }
                        } else {
                            for (int i = 0; i < take; i++) {
                                double sum = 0.0d;
                                for (int c = 0; c < channels; c++) {
                                    sum += chData[c][indexOut[c] + i];
                                }
                                left[count++] = (float) (sum / channels);
                            }
                        }
                        vd.synthesis_read(available);
                    }
                }
                if (og.eos() != 0) {
                    eos = true;
                }
            }

            if (count == 0) {
                throw new IOException("Ogg Vorbis stream contains no audio samples");
            }
            float[] mono = channels == 2
                    ? PcmNormalizer.downmixStereo(left, right, count)
                    : Arrays.copyOf(left, count);
            return new PcmAudio(mono, sampleRate);
        } finally {
            if (dspInitialized) {
                vb.clear();
                vd.clear();
            }
            if (streamInitialized) {
                os.clear();
            }
            vi.clear();
            oy.clear();
        }
    }

    private static void verifyVorbisIdentificationPacket(Packet op) throws IOException {
        if (op.bytes >= 8 && startsWithAscii(op.packet_base, op.packet, "OpusHead")) {
            throw new IOException("Ogg Opus is not supported; re-encode as Ogg Vorbis, MP3, or WAV");
        }
        if (op.bytes < 7 || op.packet_base[op.packet] != 0x01
                || !startsWithAscii(op.packet_base, op.packet + 1, "vorbis")) {
            throw new IOException("Unsupported Ogg payload (expected Vorbis identification packet)");
        }
    }

    private static boolean startsWithAscii(byte[] bytes, int offset, String ascii) {
        if (offset + ascii.length() > bytes.length) {
            return false;
        }
        byte[] target = ascii.getBytes(StandardCharsets.US_ASCII);
        for (int i = 0; i < target.length; i++) {
            if (bytes[offset + i] != target[i]) {
                return false;
            }
        }
        return true;
    }

    private static boolean feedNextChunk(SyncState oy, byte[] data, int offset) {
        int len = Math.min(READ_CHUNK_BYTES, data.length - offset);
        if (len <= 0) {
            return false;
        }
        feedChunk(oy, data, offset, len);
        return true;
    }

    private static void feedChunk(SyncState oy, byte[] data, int offset, int length) {
        int index = oy.buffer(length);
        System.arraycopy(data, offset, oy.data, index, length);
        oy.wrote(length);
    }
}
