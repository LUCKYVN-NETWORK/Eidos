package me.stella.eidos.effects.sfx.codec;

import javazoom.jl.decoder.Bitstream;
import javazoom.jl.decoder.BitstreamException;
import javazoom.jl.decoder.Decoder;
import javazoom.jl.decoder.DecoderException;
import javazoom.jl.decoder.Header;
import javazoom.jl.decoder.SampleBuffer;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.util.Arrays;
import java.util.concurrent.CancellationException;
import java.util.function.BooleanSupplier;

/**
 * Isolated MP3 decoder helper backed by {@code javazoom:jlayer}. Kept separate so servers without JLayer
 * on the classpath still load {@link AudioFileDecoder} for WAV decoding.
 */
final class Mp3DecoderSupport {

    /** Standard JLayer MDCT filterbank startup delay (~529 samples). */
    private static final int JLAYER_DECODER_DELAY_SAMPLES = 529;

    private Mp3DecoderSupport() {
    }

    static PcmAudio decode(byte[] data, long maxDurationMillis, BooleanSupplier cancelled) throws IOException {
        Bitstream bitstream = new Bitstream(new ByteArrayInputStream(data));
        try {
            Decoder decoder = new Decoder();
            int sampleRate = -1;
            int channels = 1;
            int maxSamples = 0;

            float[] left = new float[16384];
            float[] right = new float[16384];
            int count = 0;
            int encoderDelayToSkip = JLAYER_DECODER_DELAY_SAMPLES;
            boolean firstFrame = true;

            while (true) {
                if (cancelled != null && cancelled.getAsBoolean()) {
                    throw new CancellationException("MP3 decode cancelled");
                }
                Header header;
                try {
                    header = bitstream.readFrame();
                } catch (BitstreamException e) {
                    throw new IOException("Malformed MP3 bitstream: " + e.getMessage(), e);
                }
                if (header == null) {
                    break;
                }
                try {
                    if (firstFrame) {
                        firstFrame = false;
                        sampleRate = header.frequency();
                        if (sampleRate < 8000 || sampleRate > 192_000) {
                            throw new IOException("Unsupported MP3 sample rate: " + sampleRate);
                        }
                        maxSamples = (int) Math.min(Integer.MAX_VALUE - 4096,
                                Math.max(1L, (sampleRate * maxDurationMillis) / 1000L));
                        // Skip Xing/Info/LAME silent metadata frame if present
                        if (isXingOrInfoFrame(header, data)) {
                            encoderDelayToSkip += header.ms_per_frame() > 0
                                    ? Math.round((header.ms_per_frame() * sampleRate) / 1000.0f)
                                    : 0;
                        }
                    }

                    SampleBuffer output = (SampleBuffer) decoder.decodeFrame(header, bitstream);
                    int bufLen = output.getBufferLength();
                    channels = Math.max(1, output.getChannelCount());
                    if (channels > 2) {
                        throw new IOException("Unsupported MP3 channel count: " + channels);
                    }
                    short[] pcm = output.getBuffer();
                    int frameSamples = bufLen / channels;

                    if (count + frameSamples > left.length) {
                        int newCap = Math.min(maxSamples + 8192, Math.max(left.length * 2, count + frameSamples));
                        if (newCap <= left.length && count >= maxSamples) {
                            break;
                        }
                        left = Arrays.copyOf(left, Math.max(newCap, count + frameSamples));
                        if (channels == 2) {
                            right = Arrays.copyOf(right, left.length);
                        }
                    }

                    for (int i = 0; i < frameSamples; i++) {
                        if (encoderDelayToSkip > 0) {
                            encoderDelayToSkip--;
                            continue;
                        }
                        if (count >= maxSamples) {
                            break;
                        }
                        if (channels == 1) {
                            left[count++] = pcm[i] / 32768.0f;
                        } else {
                            int idx = i * 2;
                            left[count] = pcm[idx] / 32768.0f;
                            right[count] = pcm[idx + 1] / 32768.0f;
                            count++;
                        }
                    }
                    if (count >= maxSamples) {
                        break;
                    }
                } catch (DecoderException e) {
                    throw new IOException("Failed to decode MP3 frame: " + e.getMessage(), e);
                } finally {
                    bitstream.closeFrame();
                }
            }

            if (sampleRate <= 0 || count == 0) {
                throw new IOException("MP3 stream contains no audio frames");
            }
            float[] mono = channels == 2
                    ? PcmNormalizer.downmixStereo(left, right, count)
                    : Arrays.copyOf(left, count);
            return new PcmAudio(mono, sampleRate);
        } finally {
            try {
                bitstream.close();
            } catch (BitstreamException ignored) {
            }
        }
    }

    private static boolean isXingOrInfoFrame(Header header, byte[] data) {
        // Lightweight scan in the first 4 KB after potential ID3v2 header for LAME/Xing encoder delay tags
        int limit = Math.min(data.length - 4, 4096);
        for (int i = 0; i <= limit; i++) {
            if ((data[i] == 'X' && data[i + 1] == 'i' && data[i + 2] == 'n' && data[i + 3] == 'g')
                    || (data[i] == 'I' && data[i + 1] == 'n' && data[i + 2] == 'f' && data[i + 3] == 'o')) {
                return header.vbr() || header.bitrate() > 0;
            }
        }
        return false;
    }
}
