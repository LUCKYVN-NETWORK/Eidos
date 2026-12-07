package me.stella.eidos.effects.sound;

import org.bukkit.Sound;
import org.bukkit.SoundCategory;
import org.jetbrains.annotations.Nullable;

import java.util.Objects;

/**
 * Immutable sound playback request supporting both Bukkit {@link Sound} and namespaced string keys.
 */
public record SoundRequest(
        @Nullable Sound sound,
        @Nullable String soundKey,
        SoundCategory category,
        float volume,
        float pitch,
        SoundPriority priority
) {

    public SoundRequest {
        if (sound == null && (soundKey == null || soundKey.isBlank())) {
            throw new IllegalArgumentException("Either sound or non-blank soundKey must be provided");
        }
        category = category == null ? SoundCategory.MASTER : category;
        priority = priority == null ? SoundPriority.IMPORTANT : priority;
    }

    public static SoundRequest of(Sound sound, float volume, float pitch) {
        return new SoundRequest(Objects.requireNonNull(sound, "sound"), null, SoundCategory.MASTER, volume, pitch, SoundPriority.IMPORTANT);
    }

    public static SoundRequest of(Sound sound, SoundCategory category, float volume, float pitch, SoundPriority priority) {
        return new SoundRequest(Objects.requireNonNull(sound, "sound"), null, category, volume, pitch, priority);
    }

    public static SoundRequest ofKey(String soundKey, float volume, float pitch) {
        return new SoundRequest(null, Objects.requireNonNull(soundKey, "soundKey"), SoundCategory.MASTER, volume, pitch, SoundPriority.IMPORTANT);
    }

    public static SoundRequest ofKey(String soundKey, SoundCategory category, float volume, float pitch, SoundPriority priority) {
        return new SoundRequest(null, Objects.requireNonNull(soundKey, "soundKey"), category, volume, pitch, priority);
    }

    public Object identityKey() {
        return sound != null ? sound : soundKey;
    }
}
