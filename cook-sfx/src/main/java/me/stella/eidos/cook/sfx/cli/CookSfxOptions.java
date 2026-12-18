package me.stella.eidos.cook.sfx.cli;

import java.nio.file.Path;
import java.util.Objects;

/**
 * Resolved CLI flags and system-property configuration for {@link CookSfxMain}.
 */
public record CookSfxOptions(
        Path cookDir,
        boolean force,
        boolean fetch,
        boolean bundleAudio,
        double maxSeconds,
        String explicitAssets,
        boolean report,
        String versionFilter
) {

    public CookSfxOptions {
        Objects.requireNonNull(cookDir, "cookDir cannot be null");
        Objects.requireNonNull(explicitAssets, "explicitAssets cannot be null");
        versionFilter = versionFilter == null ? "" : versionFilter.trim();
    }

    public CookSfxOptions(Path cookDir,
                          boolean force,
                          boolean fetch,
                          boolean bundleAudio,
                          double maxSeconds,
                          String explicitAssets,
                          boolean report) {
        this(cookDir, force, fetch, bundleAudio, maxSeconds, explicitAssets, report, "");
    }

    /**
     * Builds options from standard {@code cook.sfx.*} system properties and CLI arguments.
     */
    public static CookSfxOptions fromArgs(String[] args) {
        boolean report = false;
        String versionFilter = System.getProperty("cook.sfx.version", "").trim();
        if (args != null) {
            for (int i = 0; i < args.length; i++) {
                String arg = args[i];
                if ("--report".equalsIgnoreCase(arg)) {
                    report = true;
                } else if ("--version".equalsIgnoreCase(arg) && i + 1 < args.length) {
                    versionFilter = args[++i].trim();
                } else if (arg != null && arg.toLowerCase(java.util.Locale.ROOT).startsWith("--version=")) {
                    versionFilter = arg.substring("--version=".length()).trim();
                }
            }
        }
        Path cookDir = Path.of(System.getProperty("cook.sfx.dir", ".")).toAbsolutePath().normalize();
        boolean force = Boolean.getBoolean("cook.sfx.force");
        boolean fetch = Boolean.getBoolean("cook.sfx.fetch");
        boolean bundleAudio = Boolean.getBoolean("cook.sfx.bundle-audio");
        double maxSeconds = parseDoubleProp("cook.sfx.max-seconds", 6.0d);
        String explicitAssets = System.getProperty("cook.sfx.assets", "").trim();
        return new CookSfxOptions(cookDir, force, fetch, bundleAudio, maxSeconds, explicitAssets, report, versionFilter);
    }

    private static double parseDoubleProp(String key, double def) {
        String val = System.getProperty(key, "").trim();
        if (val.isEmpty()) {
            return def;
        }
        try {
            return Double.parseDouble(val);
        } catch (NumberFormatException ignored) {
            return def;
        }
    }
}
