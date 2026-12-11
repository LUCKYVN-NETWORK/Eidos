/**
 * Immutable value types describing virtual entities: positions, display transforms and appearance, text style
 * and armor stand state. All are safe to share between threads; "changing" one means building a new one with a
 * builder or a {@code with...} copy.
 * <p>
 * Parameters and return values are non-null unless annotated {@code @Nullable}.
 * <p>
 * Units: coordinates and translations are in blocks; yaw, pitch and armor stand poses are in degrees;
 * interpolation and teleport durations are in ticks (1 tick = 50 ms); display rotations are quaternions
 * (x, y, z, w); colours are packed ints ({@code 0xRRGGBB} for glow, {@code 0xAARRGGBB} for backgrounds); light
 * levels are 0..15 and -1 means "use the world's". Block data is the string form Bukkit parses, for example
 * {@code lever[face=floor]}.
 */
package me.stella.eidos.runtime.model;
