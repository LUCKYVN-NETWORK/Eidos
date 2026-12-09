package me.stella.eidos.platform.bridge;

import java.util.Objects;

/**
 * Parsed server version metadata from {@code Server#getBukkitVersion()}.
 */
public record PlatformVersion(int major, int minor, int patch, int key) {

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
            int patch = parts.length >= 3 ? Integer.parseInt(parts[2]) : 0;
            int key = minor * 100 + patch;
            return new PlatformVersion(major, minor, patch, key);
        } catch (NumberFormatException ex) {
            throw new IllegalArgumentException("Cannot parse numeric Bukkit version: " + bukkitVersion, ex);
        }
    }

    public String versionString() {
        return major + "." + minor + "." + patch;
    }
}
