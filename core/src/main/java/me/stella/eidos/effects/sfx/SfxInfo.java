package me.stella.eidos.effects.sfx;

import org.jetbrains.annotations.ApiStatus;

import java.util.Objects;

/**
 * Immutable summary of a compiled SFX sequence registered in Eidos.
 *
 * @param id               normalized sequence identifier
 * @param durationMillis   total synthesized duration in milliseconds
 * @param tickCount        number of 50 ms playback ticks spanned by the sequence
 * @param voiceCount       total synthesized sound events in the sequence
 * @param loudnessOffsetDb clip reference loudness in dBFS used during compilation
 */
@ApiStatus.Experimental
public record SfxInfo(
        SfxId id,
        long durationMillis,
        int tickCount,
        int voiceCount,
        float loudnessOffsetDb
) {

    public SfxInfo {
        Objects.requireNonNull(id, "id cannot be null");
        durationMillis = Math.max(0L, durationMillis);
        tickCount = Math.max(0, tickCount);
        voiceCount = Math.max(0, voiceCount);
    }

    /** @return {@code true} when compilation produced zero audible events */
    public boolean isEmpty() {
        return voiceCount == 0;
    }
}
