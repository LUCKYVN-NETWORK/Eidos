package me.stella.eidos.platform.bridge;

import java.util.Objects;

/**
 * Parsed server version metadata from {@code Server#getBukkitVersion()}.
 *
 * @param major major version, the leading number of {@code 1.21.4} (1)
 * @param minor minor version (21)
 * @param patch patch version, 0 when the version has only two parts (4)
 * @param key   {@code minor * 100 + patch}, for ordered comparison within one major version (2104)
 */
public record PlatformVersion(int major, int minor, int patch, int key) {

    /**
     * Parses a Bukkit version string such as {@code 1.21.4-R0.1-SNAPSHOT}; everything after the first dash is
     * ignored.
     *
     * @param bukkitVersion the version string, not null
     * @return the parsed version
     * @throws IllegalArgumentException if the string has fewer than two numeric parts
     * @throws NullPointerException     if {@code bukkitVersion} is null
     */
    public static PlatformVersion parse(String bukkitVersion) {
        Objects.requireNonNull(bukkitVersion, "bukkitVersion cannot be null");
        String trimmed = bukkitVersion.trim();
        int dash = trimmed.indexOf('-');
        String base = dash >= 0 ? trimmed.substring(0, dash) : trimmed;
        String[] parts = base.split("\\.");
        if (parts.length < 2) {
            throw new IllegalArgumentException("Cannot parse Bukkit version: " + bukkitVersion);
        }
        try {
            int major = Integer.parseInt(parts[0]);
            int minor = Integer.parseInt(parts[1]);
            // Calendar versions read "26.3.build.277": the third part is a label, not a patch number.
            int patch = parts.length >= 3 && !"build".equals(parts[2]) ? Integer.parseInt(parts[2]) : 0;
            int key = minor * 100 + patch;
            return new PlatformVersion(major, minor, patch, key);
        } catch (NumberFormatException ex) {
            throw new IllegalArgumentException("Cannot parse numeric Bukkit version: " + bukkitVersion, ex);
        }
    }

    /**
     * The version as Minecraft names it: {@code major.minor.patch}, except that a calendar version
     * (major 26 or higher) without a patch release has no third part.
     *
     * @return for example {@code 1.21.4}, {@code 26.3} or {@code 26.3.1}
     */
    public String versionString() {
        String line = major + "." + minor;
        return isCalendarVersion() && patch == 0 ? line : line + "." + patch;
    }

    /** Whether this is a year-based version such as {@code 26.3} rather than a {@code 1.x} one. */
    boolean isCalendarVersion() {
        return major >= 26;
    }
}
