package me.stella.eidos.effects.sfx.dictionary;

import org.jetbrains.annotations.ApiStatus;

/**
 * Binary layout constants for {@code .esdx} sound dictionary indexes and {@code .eswb} wave banks.
 */
@ApiStatus.Internal
public final class EsdxFormat {

    public static final byte[] ESDX_MAGIC = {'E', 'S', 'D', 'X'};
    public static final int FORMAT_VERSION = 1;
    public static final int ANALYZER_VERSION = 1;

    public static final byte[] ESWB_MAGIC = {'E', 'S', 'W', 'B'};
    public static final int ESWB_VERSION = 1;
    public static final int ESWB_HEADER_BYTES = 32;

    public static final int TAG_STRS = 0x53525453; // "STRS"
    public static final int TAG_EVNT = 0x544E5645; // "EVNT"
    public static final int TAG_LEAF = 0x4641454C; // "LEAF"
    public static final int TAG_WAVE = 0x45564157; // "WAVE"
    public static final int TAG_DESC = 0x43534544; // "DESC"

    public static final byte EVENT_HAS_SUBTITLE = 1;
    public static final byte EVENT_DENIED_GAMEPLAY = 1 << 1;
    public static final byte EVENT_STEREO_PRESENT = 1 << 2;

    public static final byte LEAF_STREAM = 1;
    public static final byte LEAF_PRELOAD = 1 << 1;

    public static final byte WAVE_STEREO = 1;
    public static final byte WAVE_DENIED_GAMEPLAY = 1 << 1;

    public static final int SHA1_BYTES = 20;
    public static final int PITCH_INVARIANT_BYTES = 32;
    public static final int SPECTRUM_BINS = 64;
    public static final int HEAD_BANDS = 8;
    public static final int HEAD_FRAMES = 32;
    public static final int HEAD_ENV_BYTES = HEAD_BANDS * HEAD_FRAMES; // 256
    public static final int FULL_ENV_POINTS = 32;

    public static final double MIN_SPECTRUM_HZ = 20.0d;
    public static final double SPECTRUM_BINS_PER_OCTAVE = 6.0d;

    public static final float MIN_DB = -96.0f;
    public static final float MAX_DB = 0.0f;

    private EsdxFormat() {
    }

    public static byte quantizeDb(double db) {
        if (!Double.isFinite(db)) {
            return 0;
        }
        double norm = (db - MIN_DB) / (MAX_DB - MIN_DB);
        int q = (int) Math.round(Math.max(0.0d, Math.min(1.0d, norm)) * 255.0d);
        return (byte) q;
    }

    public static float dequantizeDb(byte quantized) {
        int u = quantized & 0xFF;
        return MIN_DB + (u / 255.0f) * (MAX_DB - MIN_DB);
    }

    public static byte quantizeUnit(double value) {
        if (!Double.isFinite(value)) {
            return 0;
        }
        int q = (int) Math.round(Math.max(0.0d, Math.min(1.0d, value)) * 255.0d);
        return (byte) q;
    }

    public static float dequantizeUnit(byte quantized) {
        return (quantized & 0xFF) / 255.0f;
    }

    public static double spectrumBinFreqHz(int bin) {
        return MIN_SPECTRUM_HZ * Math.pow(2.0d, bin / SPECTRUM_BINS_PER_OCTAVE);
    }
}
