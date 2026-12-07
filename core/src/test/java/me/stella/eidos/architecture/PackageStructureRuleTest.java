package me.stella.eidos.architecture;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Enforces the AGENTS.md non-flat package tree rule across {@code core} and {@code nms/common}.
 */
class PackageStructureRuleTest {

    private static final List<String> FORBIDDEN_CORE_FLAT_DIRS = List.of(
            "execution",
            "platform",
            "runtime",
            "effects",
            "data"
    );

    @Test
    void forbidsClassesInFlatParentPackages() throws IOException {
        Path coreRoot = Path.of("src/main/java/me/stella/eidos");
        if (!Files.isDirectory(coreRoot)) {
            coreRoot = Path.of("core/src/main/java/me/stella/eidos");
        }
        assertTrue(Files.isDirectory(coreRoot), "Could not locate core source root: " + coreRoot.toAbsolutePath());

        List<String> violations = new ArrayList<>();
        for (String flatDir : FORBIDDEN_CORE_FLAT_DIRS) {
            Path dir = coreRoot.resolve(flatDir);
            if (!Files.isDirectory(dir)) {
                continue;
            }
            try (Stream<Path> entries = Files.list(dir)) {
                entries.filter(p -> Files.isRegularFile(p) && p.getFileName().toString().endsWith(".java"))
                        .forEach(p -> violations.add(dir.relativize(p).toString() + " inside flat " + flatDir));
            }
        }

        Path nmsCommonFlat = coreRoot.getParent().getParent().getParent().getParent().getParent()
                .resolve("nms/common/src/main/java/me/stella/eidos/nms/common");
        if (Files.isDirectory(nmsCommonFlat)) {
            try (Stream<Path> entries = Files.list(nmsCommonFlat)) {
                entries.filter(p -> Files.isRegularFile(p) && p.getFileName().toString().endsWith(".java"))
                        .forEach(p -> violations.add(p.getFileName() + " inside flat nms/common"));
            }
        }

        assertTrue(violations.isEmpty(),
                "Flat parent packages are forbidden by AGENTS.md. Move classes to domain sub-packages: " + violations);
    }
}
