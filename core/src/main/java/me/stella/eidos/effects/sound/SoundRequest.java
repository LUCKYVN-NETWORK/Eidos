package me.stella.eidos.effects.sound;

import org.bukkit.Sound;
import org.bukkit.SoundCategory;
import org.jetbrains.annotations.Nullable;

import java.util.Objects;

/**
 * Immutable sound playback request supporting both Bukkit {@link Sound} and namespaced string keys.
 *
 * <p>Requests from {@link #of(Sound, float, float)} and {@link #ofKey(String, float, float)} use
 * {@link SoundCategory#MASTER} (the category of Bukkit's {@code World.playSound(location, sound, volume, pitch)})
 * and {@link SoundPriority#IMPORTANT}; change them with {@link #withCategory} and {@link #withPriority}.
 *
 * @param sound    the Bukkit sound, or null when {@code soundKey} is used
 * @param soundKey the namespaced sound key, or null when {@code sound} is used
 * @param category the mixer category, null is replaced by {@link SoundCategory#MASTER}
 * @param volume   volume, where 1.0 is full volume
 * @param pitch    pitch multiplier
 * @param priority drop priority under load, null is replaced by {@link SoundPriority#IMPORTANT}
 */
public record SoundRequest(
        @Nullable Sound sound,
        @Nullable String soundKey,
        SoundCategory category,
        float volume,
        float pitch,
        SoundPriority priority
) {

    /**
     * @throws IllegalArgumentException if {@code sound} is null and {@code soundKey} is null or blank
     */
    public SoundRequest {
        if (sound == null && (soundKey == null || soundKey.isBlank())) {
            throw new IllegalArgumentException("Either sound or non-blank soundKey must be provided");
        }
        category = category == null ? SoundCategory.MASTER : category;
        priority = priority == null ? SoundPriority.IMPORTANT : priority;
    }

    /**
     * @param sound  the Bukkit sound, not null
     * @param volume volume, where 1.0 is full volume
     * @param pitch  pitch multiplier
     * @return a {@link SoundCategory#MASTER}, {@link SoundPriority#IMPORTANT} request
     */
    public static SoundRequest of(Sound sound, float volume, float pitch) {
        return new SoundRequest(Objects.requireNonNull(sound, "sound"), null, SoundCategory.MASTER, volume, pitch, SoundPriority.IMPORTANT);
    }

    /**
     * @param soundKey namespaced sound key such as {@code minecraft:block.note_block.pling}, not null or blank
     * @param volume   volume, where 1.0 is full volume
     * @param pitch    pitch multiplier
     * @return a {@link SoundCategory#MASTER}, {@link SoundPriority#IMPORTANT} request
     */
    public static SoundRequest ofKey(String soundKey, float volume, float pitch) {
        return new SoundRequest(null, Objects.requireNonNull(soundKey, "soundKey"), SoundCategory.MASTER, volume, pitch, SoundPriority.IMPORTANT);
    }

    /**
     * @param category the mixer category, not null
     * @return a copy using {@code category}
     */
    public SoundRequest withCategory(SoundCategory category) {
        return new SoundRequest(sound, soundKey, Objects.requireNonNull(category, "category"), volume, pitch, priority);
    }

    /**
     * @param priority the drop priority, not null
     * @return a copy using {@code priority}
     */
    public SoundRequest withPriority(SoundPriority priority) {
        return new SoundRequest(sound, soundKey, category, volume, pitch, Objects.requireNonNull(priority, "priority"));
    }

    /**
     * @return the object identifying the sound for merging and cooldowns: the {@link Sound} when present,
     * otherwise the key
     */
    public Object identityKey() {
        return sound != null ? sound : soundKey;
    }
}
