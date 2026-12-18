package me.stella.eidos.effects.sfx.dsp;

import me.stella.eidos.effects.sfx.SfxId;
import me.stella.eidos.effects.sfx.SfxInfo;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.Nullable;

import java.util.Arrays;
import java.util.Objects;

/**
 * Engine-only immutable packed representation of a Fourier-compiled SFX sequence.
 * <p>
 * Voices are stored in contiguous struct-of-arrays ordered by 50 ms playback tick ({@code tickOffsets[t]} to
 * {@code tickOffsets[t + 1]}), keeping per-tick emission O(voicesInTick) with zero object churn.
 */
@ApiStatus.Internal
public final class CompiledSfx {

    public static final int ANALYZER_VERSION = 1;
    public static final long TICK_MILLIS = 50L;

    private final SfxId id;
    private final long durationMillis;
    private final int tickCount;
    private final float loudnessOffsetDb;
    private final String sourceSha256;
    private final int analyzerVersion;
    private final long optionsHash;
    private final SfxInstrumentPalette palette;
    private final String dictionarySha256;
    private final boolean bankComplete;

    private final int[] tickOffsets;
    private final byte[] instrumentIndices;
    private final int[] variantIds;
    private final String[] soundKeys;
    private final int[] attenuationDistances;
    private final int[] sourceDurationMillis;
    private final float[] soundPitchMultipliers;
    private final float[] soundVolumeMultipliers;
    private final float[] baseFreqsHz;
    private final float[] pitches;
    private final float[] volumes;
    private final byte[] salience;
    private final float[] brightness;
    private final long[] seeds;
    private final float peakVolume;

    public CompiledSfx(SfxId id,
                       long durationMillis,
                       int tickCount,
                       float loudnessOffsetDb,
                       String sourceSha256,
                       int analyzerVersion,
                       long optionsHash,
                       SfxInstrumentPalette palette,
                       int[] tickOffsets,
                       byte[] instrumentIndices,
                       float[] baseFreqsHz,
                       float[] pitches,
                       float[] volumes,
                       byte[] salience,
                       float[] brightness,
                       long[] seeds) {
        this(id, durationMillis, tickCount, loudnessOffsetDb, sourceSha256, analyzerVersion, optionsHash,
                palette, "", false, tickOffsets, instrumentIndices,
                defaultVariantIds(instrumentIndices.length),
                resolvePaletteSoundKeys(palette, instrumentIndices),
                filledIntArray(instrumentIndices.length, 16),
                resolvePaletteDurations(palette, instrumentIndices, pitches),
                filledFloatArray(instrumentIndices.length, 1.0f),
                filledFloatArray(instrumentIndices.length, 1.0f),
                baseFreqsHz, pitches, volumes, salience, brightness, seeds);
    }

    public CompiledSfx(SfxId id,
                       long durationMillis,
                       int tickCount,
                       float loudnessOffsetDb,
                       String sourceSha256,
                       int analyzerVersion,
                       long optionsHash,
                       SfxInstrumentPalette palette,
                       String dictionarySha256,
                       boolean bankComplete,
                       int[] tickOffsets,
                       byte[] instrumentIndices,
                       int[] variantIds,
                       String[] soundKeys,
                       int[] attenuationDistances,
                       int[] sourceDurationMillis,
                       float[] soundPitchMultipliers,
                       float[] soundVolumeMultipliers,
                       float[] baseFreqsHz,
                       float[] pitches,
                       float[] volumes,
                       byte[] salience,
                       float[] brightness,
                       long[] seeds) {
        this.id = Objects.requireNonNull(id, "id cannot be null");
        this.durationMillis = Math.max(0L, durationMillis);
        this.tickCount = Math.max(0, tickCount);
        this.loudnessOffsetDb = loudnessOffsetDb;
        this.sourceSha256 = Objects.requireNonNull(sourceSha256, "sourceSha256 cannot be null");
        this.analyzerVersion = analyzerVersion;
        this.optionsHash = optionsHash;
        this.palette = Objects.requireNonNull(palette, "palette cannot be null");
        this.dictionarySha256 = dictionarySha256 == null ? "" : dictionarySha256;
        this.bankComplete = bankComplete;
        this.tickOffsets = tickOffsets;
        this.instrumentIndices = instrumentIndices;
        this.variantIds = variantIds;
        this.soundKeys = soundKeys;
        this.attenuationDistances = attenuationDistances;
        this.sourceDurationMillis = sourceDurationMillis;
        this.soundPitchMultipliers = soundPitchMultipliers;
        this.soundVolumeMultipliers = soundVolumeMultipliers;
        this.baseFreqsHz = baseFreqsHz;
        this.pitches = pitches;
        this.volumes = volumes;
        this.salience = salience;
        this.brightness = brightness;
        this.seeds = seeds;

        float maxVol = 0.0f;
        for (int i = 0; i < volumes.length; i++) {
            float effective = volumes[i] * soundVolumeMultipliers[i];
            if (effective > maxVol) {
                maxVol = effective;
            }
        }
        this.peakVolume = maxVol;
    }

    private static int[] defaultVariantIds(int len) {
        int[] arr = new int[len];
        Arrays.fill(arr, -1);
        return arr;
    }

    private static String[] resolvePaletteSoundKeys(SfxInstrumentPalette palette, byte[] instrumentIndices) {
        String[] keys = new String[instrumentIndices.length];
        for (int i = 0; i < instrumentIndices.length; i++) {
            keys[i] = palette.byIndex(instrumentIndices[i] & 0xFF).soundKey();
        }
        return keys;
    }

    private static int[] resolvePaletteDurations(SfxInstrumentPalette palette, byte[] instrumentIndices, float[] pitches) {
        int[] durs = new int[instrumentIndices.length];
        for (int i = 0; i < instrumentIndices.length; i++) {
            SfxInstrument inst = palette.byIndex(instrumentIndices[i] & 0xFF);
            durs[i] = (int) Math.round(inst.effectiveDecayMillis(pitches[i]));
        }
        return durs;
    }

    private static int[] filledIntArray(int len, int value) {
        int[] arr = new int[len];
        Arrays.fill(arr, value);
        return arr;
    }

    private static float[] filledFloatArray(int len, float value) {
        float[] arr = new float[len];
        Arrays.fill(arr, value);
        return arr;
    }

    public static CompiledSfx empty(SfxId id,
                                    long durationMillis,
                                    String sourceSha256,
                                    long optionsHash,
                                    SfxInstrumentPalette palette) {
        return empty(id, durationMillis, sourceSha256, optionsHash, palette, "", false);
    }

    public static CompiledSfx empty(SfxId id,
                                    long durationMillis,
                                    String sourceSha256,
                                    long optionsHash,
                                    SfxInstrumentPalette palette,
                                    String dictionarySha256,
                                    boolean bankComplete) {
        return new CompiledSfx(
                id, durationMillis, 0, -96.0f, sourceSha256, ANALYZER_VERSION, optionsHash, palette,
                dictionarySha256, bankComplete,
                new int[]{0}, new byte[0], new int[0], new String[0], new int[0], new int[0],
                new float[0], new float[0], new float[0], new float[0], new float[0],
                new byte[0], new float[0], new long[0]
        );
    }

    public SfxId id() {
        return id;
    }

    public long durationMillis() {
        return durationMillis;
    }

    public int tickCount() {
        return tickCount;
    }

    public int voiceCount() {
        return soundKeys.length;
    }

    public float loudnessOffsetDb() {
        return loudnessOffsetDb;
    }

    public String sourceSha256() {
        return sourceSha256;
    }

    public int analyzerVersion() {
        return analyzerVersion;
    }

    public long optionsHash() {
        return optionsHash;
    }

    public SfxInstrumentPalette palette() {
        return palette;
    }

    public String dictionarySha256() {
        return dictionarySha256;
    }

    public boolean bankComplete() {
        return bankComplete;
    }

    public boolean isDictionaryBacked() {
        return !dictionarySha256.isEmpty();
    }

    public float peakVolume() {
        return peakVolume;
    }

    public int tickStart(int tick) {
        return tick >= 0 && tick < tickCount ? tickOffsets[tick] : 0;
    }

    public int tickEnd(int tick) {
        return tick >= 0 && tick < tickCount ? tickOffsets[tick + 1] : 0;
    }

    public SfxInstrument instrument(int voiceIdx) {
        return palette.byIndex(instrumentIndices[voiceIdx] & 0xFF);
    }

    public int variantId(int voiceIdx) {
        return variantIds[voiceIdx];
    }

    public String soundKey(int voiceIdx) {
        return soundKeys[voiceIdx];
    }

    public int attenuationDistance(int voiceIdx) {
        return attenuationDistances[voiceIdx];
    }

    public int sourceDurationMillis(int voiceIdx) {
        return sourceDurationMillis[voiceIdx];
    }

    public float soundPitchMultiplier(int voiceIdx) {
        return soundPitchMultipliers[voiceIdx];
    }

    public float soundVolumeMultiplier(int voiceIdx) {
        return soundVolumeMultipliers[voiceIdx];
    }

    public float baseFreqHz(int voiceIdx) {
        return baseFreqsHz[voiceIdx];
    }

    public float pitch(int voiceIdx) {
        return pitches[voiceIdx];
    }

    public float volume(int voiceIdx) {
        return volumes[voiceIdx];
    }

    public int salience(int voiceIdx) {
        return salience[voiceIdx] & 0xFF;
    }

    public float brightness(int voiceIdx) {
        return brightness[voiceIdx];
    }

    public long seed(int voiceIdx) {
        return seeds[voiceIdx];
    }

    /**
     * Computes the maximum audible radius across all voices using Minecraft's {@code attDist * max(1, vol)}.
     */
    public double maxAudibleRadius(float requestVolumeScale) {
        if (voiceCount() == 0) {
            return 0.0d;
        }
        double maxR = 0.0d;
        for (int i = 0; i < voiceCount(); i++) {
            double instVol = volumes[i] * soundVolumeMultipliers[i] * requestVolumeScale;
            double r = attenuationDistances[i] * Math.max(1.0d, instVol);
            if (r > maxR) {
                maxR = r;
            }
        }
        return maxR;
    }

    /**
     * Returns the audible radius for a single voice {@code voiceIdx} at {@code requestVolumeScale}.
     */
    public double voiceAudibleRadius(int voiceIdx, float requestVolumeScale) {
        double instVol = volumes[voiceIdx] * soundVolumeMultipliers[voiceIdx] * requestVolumeScale;
        return attenuationDistances[voiceIdx] * Math.max(1.0d, instVol);
    }

    /**
     * Resolves a replacement voice key if {@code voiceIdx} is palette-backed; returns {@code null} when
     * dictionary-backed revoicing is handled externally.
     */
    public @Nullable SfxInstrument legacyInstrumentOrNull(int voiceIdx) {
        return variantIds[voiceIdx] >= 0 ? null : instrument(voiceIdx);
    }

    public SfxInfo toInfo() {
        return new SfxInfo(id, durationMillis, tickCount, voiceCount(), loudnessOffsetDb);
    }
}
