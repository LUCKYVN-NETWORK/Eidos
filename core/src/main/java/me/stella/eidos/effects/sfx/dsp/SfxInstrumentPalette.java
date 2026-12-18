package me.stella.eidos.effects.sfx.dsp;

import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.Nullable;

import java.util.List;

/**
 * Engine-only palette of vanilla Minecraft sound instruments covering ~46–2960 Hz tonally plus three
 * broadband percussive/noise textures.
 */
@ApiStatus.Internal
public final class SfxInstrumentPalette {

    private static final SfxInstrumentPalette VANILLA_HYBRID = createVanillaHybrid();

    private final List<SfxInstrument> instruments;
    private final List<SfxInstrument> tonal;
    private final @Nullable SfxInstrument lowPerc;
    private final @Nullable SfxInstrument midPerc;
    private final @Nullable SfxInstrument highPerc;

    private SfxInstrumentPalette(List<SfxInstrument> instruments) {
        this.instruments = List.copyOf(instruments);
        this.tonal = instruments.stream().filter(i -> i.role() == SfxInstrument.Role.TONAL).toList();
        this.lowPerc = instruments.stream().filter(i -> i.role() == SfxInstrument.Role.PERCUSSIVE_LOW).findFirst().orElse(null);
        this.midPerc = instruments.stream().filter(i -> i.role() == SfxInstrument.Role.PERCUSSIVE_MID).findFirst().orElse(null);
        this.highPerc = instruments.stream().filter(i -> i.role() == SfxInstrument.Role.PERCUSSIVE_HIGH).findFirst().orElse(null);
    }

    public static SfxInstrumentPalette vanillaHybrid() {
        return VANILLA_HYBRID;
    }

    private static SfxInstrumentPalette createVanillaHybrid() {
        byte idx = 0;
        // Note block base frequencies at pitch 1.0 correspond to F# of each octave (2^(0/12) * base):
        // bass F#2 (92.50 Hz), guitar F#3 (185.00 Hz), harp/bit F#4 (369.99 Hz), flute F#5 (739.99 Hz), chime F#6 (1479.98 Hz)
        return new SfxInstrumentPalette(List.of(
                new SfxInstrument(idx++, "minecraft:block.note_block.bass", SfxInstrument.Role.TONAL,
                        92.50d, 46.25d, 185.00d, 550, 1.15f, 0.25f),
                new SfxInstrument(idx++, "minecraft:block.note_block.guitar", SfxInstrument.Role.TONAL,
                        185.00d, 92.50d, 369.99d, 650, 1.05f, 0.45f),
                new SfxInstrument(idx++, "minecraft:block.note_block.harp", SfxInstrument.Role.TONAL,
                        369.99d, 185.00d, 739.99d, 750, 1.00f, 0.45f),
                new SfxInstrument(idx++, "minecraft:block.note_block.bit", SfxInstrument.Role.TONAL,
                        369.99d, 185.00d, 739.99d, 500, 0.85f, 0.85f),
                new SfxInstrument(idx++, "minecraft:block.note_block.flute", SfxInstrument.Role.TONAL,
                        739.99d, 369.99d, 1479.98d, 800, 0.95f, 0.35f),
                new SfxInstrument(idx++, "minecraft:block.note_block.chime", SfxInstrument.Role.TONAL,
                        1479.98d, 739.99d, 2959.96d, 900, 0.82f, 0.75f),
                new SfxInstrument(idx++, "minecraft:block.note_block.basedrum", SfxInstrument.Role.PERCUSSIVE_LOW,
                        90.0d, 35.0d, 220.0d, 220, 1.05f, 0.2f),
                new SfxInstrument(idx++, "minecraft:block.note_block.snare", SfxInstrument.Role.PERCUSSIVE_MID,
                        900.0d, 220.0d, 3200.0d, 180, 0.92f, 0.6f),
                new SfxInstrument(idx, "minecraft:block.note_block.hat", SfxInstrument.Role.PERCUSSIVE_HIGH,
                        4500.0d, 2800.0d, 11000.0d, 120, 0.78f, 0.9f)
        ));
    }

    public SfxInstrument byIndex(int index) {
        return instruments.get(index);
    }

    public int size() {
        return instruments.size();
    }

    public @Nullable SfxInstrument lowPercussive() {
        return lowPerc;
    }

    public @Nullable SfxInstrument midPercussive() {
        return midPerc;
    }

    public @Nullable SfxInstrument highPercussive() {
        return highPerc;
    }

    /**
     * Selects the tonal instrument whose native [0.5, 2.0] pitch range covers {@code targetFreqHz},
     * preferring pitch multipliers close to 1.0 and matching spectral {@code brightness} in [0, 1].
     * Returns {@code null} if {@code targetFreqHz} lies outside the tonal palette.
     */
    public @Nullable SfxInstrument selectTonal(double targetFreqHz, float brightness) {
        SfxInstrument best = null;
        double bestCost = Double.POSITIVE_INFINITY;
        for (SfxInstrument inst : tonal) {
            if (!inst.supportsFrequency(targetFreqHz)) {
                continue;
            }
            double pitchRatio = targetFreqHz / inst.baseFrequencyHz();
            double pitchDist = Math.abs(Math.log(pitchRatio) / Math.log(2.0d));
            double brightDist = Math.abs(brightness - inst.brightnessPreference());
            double cost = pitchDist + 0.55d * brightDist;
            if (cost < bestCost) {
                bestCost = cost;
                best = inst;
            }
        }
        return best;
    }

    /**
     * Folds {@code freqHz} by octaves into the tonal palette range if needed (used during analysis for out-of-range
     * tones), returning the chosen instrument and folded frequency.
     */
    public double foldIntoTonalRange(double freqHz) {
        if (tonal.isEmpty() || freqHz <= 0.0d) {
            return freqHz;
        }
        double minHz = tonal.stream().mapToDouble(SfxInstrument::minFrequencyHz).min().orElse(46.25d);
        double maxHz = tonal.stream().mapToDouble(SfxInstrument::maxFrequencyHz).max().orElse(2959.96d);
        double f = freqHz;
        while (f < minHz) {
            f *= 2.0d;
        }
        while (f > maxHz) {
            f *= 0.5d;
        }
        return f;
    }
}
