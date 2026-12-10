package me.stella.eidos.effects.sound;

/**
 * Importance of a sound, deciding what is dropped first when sounds are saturated or a connection is congested.
 *
 * <ul>
 *   <li>{@link #CRITICAL}: kept first when the per-tick cap is exceeded, never limited by the per-sound
 *       cooldown or the per-player token bucket, and never shed on congestion.</li>
 *   <li>{@link #IMPORTANT}: subject to cooldown and token bucket. Shed for a viewer whose connection is in the
 *       RED or CRITICAL congestion level. For a viewer farther away than 80% of the range
 *       (squared distance above {@code 0.64 * range^2}) it is treated as {@link #AMBIENT} for that viewer.</li>
 *   <li>{@link #AMBIENT}: subject to cooldown and token bucket. Shed for any viewer whose connection is not
 *       in the GREEN congestion level or whose channel is not writable. Dropped first when the per-tick
 *       cap is exceeded.</li>
 * </ul>
 *
 * Sounds with the same sound, category, volume and pitch in the same half-block cell within one tick are
 * merged into one and keep the highest of their priorities.
 */
public enum SoundPriority {
    CRITICAL,
    IMPORTANT,
    AMBIENT
}
