package me.stella.eidos.nms.common.architecture;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@code nms/common} is wrapper code only: it is compiled once and runs on every supported version, so no
 * source in it may reference server internals and the module may not depend on a server jar. Version
 * modules compile those against their own jar.
 */
class ComposedLayerIsolationTest {

    private static final List<String> FORBIDDEN = List.of(
            "net.minecraft.",
            "com.mojang.",
            "org.bukkit.craftbukkit.",
            "io.papermc.paper.adventure.",
            "io.netty."
    );

    /** POM fragments that would put a server jar or Netty on the module's classpath. */
    private static final List<String> FORBIDDEN_POM = List.of(
            "<systemPath>",
            "${eidos.nms.",
            "<artifactId>netty",
            "<artifactId>leaf",
            "<artifactId>paper-server",
            "<artifactId>spigot</artifactId>"
    );

    @Test
    void noSourceReferencesServerInternals() throws IOException {
        Path root = moduleDir().resolve("src/main/java");
        assertTrue(Files.isDirectory(root), "Could not locate nms/common sources: " + root.toAbsolutePath());

        List<String> violations = new ArrayList<>();
        int scanned = 0;
        try (Stream<Path> files = Files.walk(root)) {
            for (Path file : files.filter(p -> p.toString().endsWith(".java")).toList()) {
                scanned++;
                List<String> lines = Files.readAllLines(file);
                for (int i = 0; i < lines.size(); i++) {
                    for (String prefix : FORBIDDEN) {
                        if (lines.get(i).contains(prefix)) {
                            violations.add(root.relativize(file) + ":" + (i + 1) + " references " + prefix);
                        }
                    }
                }
            }
        }
        assertTrue(scanned > 0, "No sources found under " + root.toAbsolutePath());
        assertTrue(violations.isEmpty(), "nms/common must stay version-neutral: " + violations);
    }

    @Test
    void moduleDependsOnNoServerJar() throws IOException {
        Path pom = moduleDir().resolve("pom.xml");
        assertTrue(Files.isRegularFile(pom), "Could not locate nms/common pom: " + pom.toAbsolutePath());
        String text = Files.readString(pom);
        List<String> violations = new ArrayList<>();
        for (String fragment : FORBIDDEN_POM) {
            if (text.contains(fragment)) {
                violations.add(fragment);
            }
        }
        assertTrue(violations.isEmpty(), "nms/common must not depend on a server jar: " + violations);
    }

    private static Path moduleDir() {
        Path here = Path.of("");
        return Files.isDirectory(here.resolve("src/main/java/me/stella/eidos/nms/common"))
                ? here
                : Path.of("nms/common");
    }
}
