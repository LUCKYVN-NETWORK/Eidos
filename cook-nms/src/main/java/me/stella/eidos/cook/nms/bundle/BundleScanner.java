package me.stella.eidos.cook.nms.bundle;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.stream.Stream;

/**
 * Discovers bundle JAR paths from CLI file and directory arguments in deterministic sorted order.
 */
public final class BundleScanner {

    private BundleScanner() {
    }

    /**
     * Collects all existing regular {@code .jar} files across {@code inputs}, skipping absent entries.
     */
    public static List<Path> scan(List<Path> inputs) throws IOException {
        Objects.requireNonNull(inputs, "inputs cannot be null");
        List<Path> bundles = new ArrayList<>();
        for (Path input : inputs) {
            Path normalized = input.toAbsolutePath().normalize();
            if (Files.isDirectory(normalized)) {
                try (Stream<Path> s = Files.list(normalized)) {
                    s.filter(f -> Files.isRegularFile(f) && f.getFileName().toString().endsWith(".jar"))
                            .sorted()
                            .forEach(bundles::add);
                }
            } else if (Files.isRegularFile(normalized)) {
                bundles.add(normalized);
            } else {
                System.out.println("[cook-nms] skipping missing input " + normalized);
            }
        }
        return bundles;
    }
}
