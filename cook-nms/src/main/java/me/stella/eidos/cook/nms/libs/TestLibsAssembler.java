package me.stella.eidos.cook.nms.libs;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.jar.Attributes;
import java.util.jar.JarOutputStream;
import java.util.jar.Manifest;
import java.util.stream.Stream;

/**
 * Flattens unpacked server runtime libraries into a directory and generates a {@code _classpath.jar}
 * manifest entry referencing all collected JARs in deterministic order.
 */
public final class TestLibsAssembler {

    private TestLibsAssembler() {
    }

    /**
     * Copies all JARs beneath {@code librariesDir} into {@code destDir} and writes {@code _classpath.jar}.
     */
    public static void assemble(Path librariesDir, Path destDir) throws IOException {
        Objects.requireNonNull(librariesDir, "librariesDir cannot be null");
        Objects.requireNonNull(destDir, "destDir cannot be null");
        if (!Files.isDirectory(librariesDir)) {
            throw new IllegalStateException("Expected unpacked libraries directory at " + librariesDir);
        }
        Files.createDirectories(destDir);
        List<String> names = new ArrayList<>();
        try (Stream<Path> walk = Files.walk(librariesDir)) {
            List<Path> jars = walk
                    .filter(Files::isRegularFile)
                    .filter(p -> p.getFileName().toString().endsWith(".jar"))
                    .sorted(Comparator.comparing(p -> p.getFileName().toString()))
                    .toList();
            for (Path jar : jars) {
                String name = jar.getFileName().toString();
                Files.copy(jar, destDir.resolve(name), StandardCopyOption.REPLACE_EXISTING);
                names.add(name);
            }
        }
        Manifest manifest = new Manifest();
        manifest.getMainAttributes().put(Attributes.Name.MANIFEST_VERSION, "1.0");
        manifest.getMainAttributes().put(Attributes.Name.CLASS_PATH, String.join(" ", names));
        Path classpathJar = destDir.resolve("_classpath.jar");
        try (JarOutputStream ignored = new JarOutputStream(Files.newOutputStream(classpathJar), manifest)) {
            // Manifest written by JarOutputStream constructor.
        }
        System.out.println("[cook-nms] assembled " + names.size() + " test libs -> " + classpathJar);
    }
}
