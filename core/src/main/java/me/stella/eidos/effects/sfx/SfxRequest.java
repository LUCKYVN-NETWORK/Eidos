package me.stella.eidos.effects.sfx;

import me.stella.eidos.effects.sound.SoundPriority;
import org.bukkit.SoundCategory;
import org.jetbrains.annotations.ApiStatus;

import java.util.Objects;

/**
 * Immutable playback request for a synthesized SFX sequence identified by {@link SfxId}.
 * <p>
 * Requests created from {@link #of(SfxId)} and {@link #of(String)} default to
 * {@link SoundCategory#MASTER}, {@code volumeScale = 1.0f}, {@code pitchShiftSemitones = 0.0f}, and
 * {@link SoundPriority#IMPORTANT}; customize them with {@link #withCategory}, {@link #withVolume},
 * {@link #withPitchShift}, {@link #withPitchScale}, and {@link #withPriority}.
 */
@ApiStatus.Experimental
public final class SfxRequest {

    private static final float MIN_PITCH_SHIFT_SEMITONES = -24.0f;
    private static final float MAX_PITCH_SHIFT_SEMITONES = 24.0f;

    private final SfxId id;
    private final SoundCategory category;
    private final float volumeScale;
    private final float pitchShiftSemitones;
    private final SoundPriority priority;

    private SfxRequest(SfxId id,
                       SoundCategory category,
                       float volumeScale,
                       float pitchShiftSemitones,
                       SoundPriority priority) {
        this.id = Objects.requireNonNull(id, "id cannot be null");
        this.category = Objects.requireNonNull(category, "category cannot be null");
        if (!Float.isFinite(volumeScale) || volumeScale < 0.0f) {
            throw new IllegalArgumentException("volumeScale must be finite and >= 0: " + volumeScale);
        }
        if (!Float.isFinite(pitchShiftSemitones)) {
            throw new IllegalArgumentException("pitchShiftSemitones must be finite: " + pitchShiftSemitones);
        }
        this.volumeScale = volumeScale;
        this.pitchShiftSemitones = Math.max(MIN_PITCH_SHIFT_SEMITONES,
                Math.min(MAX_PITCH_SHIFT_SEMITONES, pitchShiftSemitones));
        this.priority = Objects.requireNonNull(priority, "priority cannot be null");
    }

    /**
     * Creates a request with {@link SoundCategory#MASTER}, unit volume, zero pitch shift, and
     * {@link SoundPriority#IMPORTANT}.
     *
     * @param id synthesized sequence identifier, not null
     * @return a new request
     * @throws NullPointerException if {@code id} is null
     */
    public static SfxRequest of(SfxId id) {
        return new SfxRequest(id, SoundCategory.MASTER, 1.0f, 0.0f, SoundPriority.IMPORTANT);
    }

    /**
     * Parses {@code id} via {@link SfxId#parse(String)} and creates a request with default options.
     *
     * @param id sequence identifier string (e.g. {@code "laser"} or {@code "myplugin:laser"}), not null or blank
     * @return a new request
     * @throws IllegalArgumentException if {@code id} is invalid
     * @throws NullPointerException     if {@code id} is null
     */
    public static SfxRequest of(String id) {
        return of(SfxId.parse(id));
    }

    /**
     * Creates a request with the given volume multiplier.
     *
     * @param id          synthesized sequence identifier, not null
     * @param volumeScale linear volume multiplier ({@code 1.0f} is compiled loudness), finite and {@code >= 0}
     * @return a new request
     */
    public static SfxRequest of(SfxId id, float volumeScale) {
        return new SfxRequest(id, SoundCategory.MASTER, volumeScale, 0.0f, SoundPriority.IMPORTANT);
    }

    /**
     * Creates a request with the given volume multiplier.
     *
     * @param id          sequence identifier string, not null or blank
     * @param volumeScale linear volume multiplier ({@code 1.0f} is compiled loudness), finite and {@code >= 0}
     * @return a new request
     */
    public static SfxRequest of(String id, float volumeScale) {
        return of(SfxId.parse(id), volumeScale);
    }

    /** @return the target sequence identifier */
    public SfxId id() {
        return id;
    }

    /** @return the Minecraft sound mixer category */
    public SoundCategory category() {
        return category;
    }

    /** @return linear volume multiplier applied at playback */
    public float volumeScale() {
        return volumeScale;
    }

    /** @return pitch transposition in semitones, clamped to [-24, +24] */
    public float pitchShiftSemitones() {
        return pitchShiftSemitones;
    }

    /** @return priority used under congestion and voice-budget pressure */
    public SoundPriority priority() {
        return priority;
    }

    /**
     * Returns a copy using {@code category}.
     *
     * @param category mixer category, not null
     * @return updated request
     */
    public SfxRequest withCategory(SoundCategory category) {
        return new SfxRequest(id, category, volumeScale, pitchShiftSemitones, priority);
    }

    /**
     * Returns a copy with {@code volumeScale} as the volume multiplier.
     *
     * @param volumeScale finite multiplier {@code >= 0}
     * @return updated request
     */
    public SfxRequest withVolume(float volumeScale) {
        return new SfxRequest(id, category, volumeScale, pitchShiftSemitones, priority);
    }

    /**
     * Returns a copy transposed by {@code semitones} (clamped to {@code [-24, +24]}). Transposition re-voices
     * notes into the best-fitting vanilla instrument rather than flat-clamping client pitches.
     *
     * @param semitones finite semitone offset
     * @return updated request
     */
    public SfxRequest withPitchShift(float semitones) {
        return new SfxRequest(id, category, volumeScale, semitones, priority);
    }

    /**
     * Returns a copy transposed by a frequency multiplier (converted to semitones via {@code 12 * log2(scale)}).
     *
     * @param pitchScale positive finite frequency multiplier (e.g. {@code 2.0f} for one octave up)
     * @return updated request
     * @throws IllegalArgumentException if {@code pitchScale} is not finite or {@code <= 0}
     */
    public SfxRequest withPitchScale(float pitchScale) {
        if (!Float.isFinite(pitchScale) || pitchScale <= 0.0f) {
            throw new IllegalArgumentException("pitchScale must be finite and > 0: " + pitchScale);
        }
        float semitones = (float) (12.0d * (Math.log(pitchScale) / Math.log(2.0d)));
        return new SfxRequest(id, category, volumeScale, semitones, priority);
    }

    /**
     * Returns a copy using {@code priority}.
     *
     * @param priority delivery priority, not null
     * @return updated request
     */
    public SfxRequest withPriority(SoundPriority priority) {
        return new SfxRequest(id, category, volumeScale, pitchShiftSemitones, priority);
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) {
            return true;
        }
        if (!(o instanceof SfxRequest that)) {
            return false;
        }
        return Float.compare(volumeScale, that.volumeScale) == 0
                && Float.compare(pitchShiftSemitones, that.pitchShiftSemitones) == 0
                && id.equals(that.id)
                && category == that.category
                && priority == that.priority;
    }

    @Override
    public int hashCode() {
        return Objects.hash(id, category, volumeScale, pitchShiftSemitones, priority);
    }

    @Override
    public String toString() {
        return "SfxRequest[id=" + id
                + ", category=" + category
                + ", volumeScale=" + volumeScale
                + ", pitchShiftSemitones=" + pitchShiftSemitones
                + ", priority=" + priority + ']';
    }
}
