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
import java.util.jar.JarEntry;
import java.util.jar.JarOutputStream;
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
        boolean testLibs = Boolean.getBoolean("cook.testlibs");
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
            Path instance = instancesDir.resolve(stripJar(jar.getFileName().toString()));
            Path testLibsDir = outDir.resolve("test-libs-" + entry.id());
            boolean jarUpToDate = !force && Files.isRegularFile(target)
                    && Files.getLastModifiedTime(target).compareTo(Files.getLastModifiedTime(jar)) >= 0
                    && entry.sha256().equalsIgnoreCase(sha256(target));
            boolean libsUpToDate = !testLibs || Files.isRegularFile(testLibsDir.resolve("_classpath.jar"));
            if (jarUpToDate && libsUpToDate) {
                System.out.println("[cook-nms] " + jar.getFileName() + ": up-to-date -> " + cookDir.relativize(target));
                continue;
            }
            if (!jarUpToDate || !Files.isDirectory(instance.resolve("libraries"))) {
                cook(jar, entry, instance, target);
                cooked++;
            }
            if (testLibs && (!libsUpToDate || force)) {
                assembleTestLibs(instance.resolve("libraries"), testLibsDir);
            }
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

    private static void assembleTestLibs(Path librariesDir, Path destDir) throws IOException {
        if (!Files.isDirectory(librariesDir)) {
            throw new IllegalStateException("Expected unpacked libraries directory at " + librariesDir);
        }
        Files.createDirectories(destDir);
        List<String> names = new ArrayList<>();
        try (Stream<Path> walk = Files.walk(librariesDir)) {
            List<Path> jars = walk
                    .filter(Files::isRegularFile)
                    .filter(p -> p.getFileName().toString().endsWith(".jar"))
                    .sorted((a, b) -> a.getFileName().toString().compareTo(b.getFileName().toString()))
                    .toList();
            for (Path jar : jars) {
                String name = jar.getFileName().toString();
                Files.copy(jar, destDir.resolve(name), StandardCopyOption.REPLACE_EXISTING);
                names.add(name);
            }
        }
        StringBuilder manifest = new StringBuilder("Manifest-Version: 1.0\r\n");
        StringBuilder line = new StringBuilder("Class-Path:");
        for (String name : names) {
            if (line.length() + 1 + name.length() > 70) {
                manifest.append(line).append("\r\n");
                line = new StringBuilder(" ").append(name);
            } else {
                line.append(' ').append(name);
            }
        }
        manifest.append(line).append("\r\n\r\n");
        Path classpathJar = destDir.resolve("_classpath.jar");
        try (JarOutputStream out = new JarOutputStream(Files.newOutputStream(classpathJar))) {
            out.putNextEntry(new JarEntry("META-INF/MANIFEST.MF"));
            out.write(manifest.toString().getBytes(StandardCharsets.UTF_8));
            out.closeEntry();
        }
        System.out.println("[cook-nms] assembled " + names.size() + " test libs -> " + classpathJar);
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
