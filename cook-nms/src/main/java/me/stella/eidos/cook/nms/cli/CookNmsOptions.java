package me.stella.eidos.cook.nms.cli;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Objects;

/**
 * Resolved CLI and system-property configuration for {@link CookNmsMain}.
 *
 * @param javaVersion feature version of {@code javaExecutable}; {@link Integer#MAX_VALUE} when {@code cook.java}
 *                    names the executable, because its version is then unknown and not checked
 */
public record CookNmsOptions(
        Path cookDir,
        Path outDir,
        Path instancesDir,
        boolean force,
        boolean testLibs,
        String javaExecutable,
        int javaVersion,
        List<Path> inputs
) {

    public CookNmsOptions {
        Objects.requireNonNull(cookDir, "cookDir cannot be null");
        Objects.requireNonNull(outDir, "outDir cannot be null");
        Objects.requireNonNull(instancesDir, "instancesDir cannot be null");
        Objects.requireNonNull(javaExecutable, "javaExecutable cannot be null");
        inputs = List.copyOf(Objects.requireNonNull(inputs, "inputs cannot be null"));
    }

    /**
     * Parses options from standard system properties and CLI positional paths.
     */
    public static CookNmsOptions fromArgs(String[] args) {
        Path cookDir = Path.of(System.getProperty("cook.dir", ".")).toAbsolutePath().normalize();
        Path outDir = cookDir.resolve("nms");
        Path instancesDir = cookDir.resolve("instances");
        boolean force = Boolean.getBoolean("cook.force");
        boolean testLibs = Boolean.getBoolean("cook.testlibs");
        String defaultJava = Path.of(
                System.getProperty("java.home"),
                "bin",
                isWindows() ? "java.exe" : "java"
        ).toString();
        String javaExecutable = System.getProperty("cook.java", defaultJava);
        int javaVersion = System.getProperty("cook.java") == null ? Runtime.version().feature() : Integer.MAX_VALUE;

        List<Path> inputs = new ArrayList<>(args.length);
        for (String arg : args) {
            if (arg != null && !arg.isBlank()) {
                inputs.add(Path.of(arg));
            }
        }
        return new CookNmsOptions(cookDir, outDir, instancesDir, force, testLibs, javaExecutable, javaVersion, inputs);
    }

    private static boolean isWindows() {
        return System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("win");
    }
}
