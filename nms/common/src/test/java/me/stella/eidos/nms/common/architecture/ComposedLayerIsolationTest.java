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
 * The composed layer is compiled once and runs on every supported version, so it must not reference
 * server internals. Version modules compile those against their own jar.
 */
class ComposedLayerIsolationTest {

    private static final List<String> FORBIDDEN = List.of(
            "net.minecraft.",
            "com.mojang.",
            "org.bukkit.craftbukkit.",
            "io.papermc.paper.adventure.",
            "io.netty."
    );

    private static final List<String> COMPOSED_SOURCES = List.of(
            "me/stella/eidos/nms/common/contract",
            "me/stella/eidos/nms/common/compose",
            "me/stella/eidos/nms/common/bridge/ComposedPlatformBridge.java"
    );

    @Test
    void composedLayerReferencesNoServerInternals() throws IOException {
        Path root = Path.of("src/main/java");
        if (!Files.isDirectory(root)) {
            root = Path.of("nms/common/src/main/java");
        }
        assertTrue(Files.isDirectory(root), "Could not locate nms/common sources: " + root.toAbsolutePath());

        List<String> violations = new ArrayList<>();
        for (String relative : COMPOSED_SOURCES) {
            Path target = root.resolve(relative);
            assertTrue(Files.exists(target), "Missing composed source path " + target);
            try (Stream<Path> files = Files.walk(target)) {
                for (Path file : files.filter(p -> p.toString().endsWith(".java")).toList()) {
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
        }
        assertTrue(violations.isEmpty(), "Composed layer must stay version-neutral: " + violations);
    }
}
