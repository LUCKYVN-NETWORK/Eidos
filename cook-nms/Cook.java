import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * Extracts patched Mojang-mapped server JARs from Paperclip/Leaper bundles without booting Minecraft.
 */
public final class Cook {

    private static final String VERSIONS_LIST = "META-INF/versions.list";

    public static void main(String[] args) throws Exception {
        if (args.length == 0) {
            System.err.println("usage: java Cook.java <dir-or-jar>...");
            System.exit(2);
        }
        Path cookDir = Path.of(System.getProperty("cook.dir", ".")).toAbsolutePath().normalize();
        Path outDir = cookDir.resolve("nms");
        Path instancesDir = cookDir.resolve("instances");
        boolean force = Boolean.getBoolean("cook.force");
        Files.createDirectories(outDir);

        List<Path> bundles = new ArrayList<>();
        for (String arg : args) {
            Path p = Path.of(arg).toAbsolutePath().normalize();
            if (Files.isDirectory(p)) {
                try (Stream<Path> s = Files.list(p)) {
                    s.filter(f -> f.getFileName().toString().endsWith(".jar")).sorted().forEach(bundles::add);
                }
            } else if (Files.isRegularFile(p)) {
                bundles.add(p);
            } else {
                System.out.println("[cook-nms] skipping missing input " + p);
            }
        }

        int cooked = 0;
        for (Path jar : bundles) {
            VersionEntry entry = readVersionEntry(jar);
            if (entry == null) {
                System.out.println("[cook-nms] " + jar.getFileName() + ": already an NMS binary - nothing to cook");
                continue;
            }
            Path target = outDir.resolve(entry.fileName());
            if (!force && Files.isRegularFile(target)
                    && Files.getLastModifiedTime(target).compareTo(Files.getLastModifiedTime(jar)) >= 0
                    && entry.sha256().equalsIgnoreCase(sha256(target))) {
                System.out.println("[cook-nms] " + jar.getFileName() + ": up-to-date -> " + cookDir.relativize(target));
                continue;
            }
            cook(jar, entry, instancesDir.resolve(stripJar(jar.getFileName().toString())), target);
            cooked++;
        }
        System.out.println("[cook-nms] done (" + cooked + " cooked)");
    }

    private static void cook(Path bundle, VersionEntry entry, Path instance, Path target) throws Exception {
        Files.createDirectories(instance);
        String java = System.getProperty("cook.java",
                Path.of(System.getProperty("java.home"), "bin", isWindows() ? "java.exe" : "java").toString());
        List<String> command = List.of(java, "-Dpaperclip.patchonly=true", "-jar", bundle.toString());
        System.out.println("[cook-nms] " + bundle.getFileName() + ": starting server instance in " + instance);

        Process process = new ProcessBuilder(command).directory(instance.toFile()).inheritIO().start();
        int exit = process.waitFor();
        if (exit != 0) {
            throw new IllegalStateException(bundle.getFileName() + ": server instance exited with code " + exit);
        }

        Path binary = instance.resolve("versions").resolve(entry.path());
        if (!Files.isRegularFile(binary)) {
            throw new IllegalStateException(bundle.getFileName() + ": expected binary not found at " + binary);
        }
        String actual = sha256(binary);
        if (!entry.sha256().equalsIgnoreCase(actual)) {
            throw new IllegalStateException(bundle.getFileName() + ": checksum mismatch for " + binary);
        }
        Files.copy(binary, target, StandardCopyOption.REPLACE_EXISTING);
        System.out.println("[cook-nms] " + bundle.getFileName() + ": cooked " + entry.id() + " -> " + target);
    }

    private static VersionEntry readVersionEntry(Path jar) throws IOException {
        try (ZipFile zip = new ZipFile(jar.toFile())) {
            ZipEntry list = zip.getEntry(VERSIONS_LIST);
            if (list == null) {
                return null;
            }
            try (InputStream in = zip.getInputStream(list)) {
                for (String line : new String(in.readAllBytes(), StandardCharsets.UTF_8).split("\\R")) {
                    String[] parts = line.trim().split("\t");
                    if (parts.length == 3) {
                        return new VersionEntry(parts[0], parts[1], parts[2]);
                    }
                }
            }
        }
        throw new IllegalStateException(jar + ": malformed " + VERSIONS_LIST);
    }

    private static String sha256(Path file) throws Exception {
        MessageDigest digest = MessageDigest.getInstance("SHA-256");
        try (InputStream in = Files.newInputStream(file)) {
            byte[] buffer = new byte[1 << 16];
            for (int n; (n = in.read(buffer)) > 0; ) {
                digest.update(buffer, 0, n);
            }
        }
        return HexFormat.of().formatHex(digest.digest());
    }

    private static String stripJar(String name) {
        return name.endsWith(".jar") ? name.substring(0, name.length() - 4) : name;
    }

    private static boolean isWindows() {
        return System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("win");
    }

    private record VersionEntry(String sha256, String id, String path) {
        String fileName() {
            return Path.of(path).getFileName().toString();
        }
    }
}
