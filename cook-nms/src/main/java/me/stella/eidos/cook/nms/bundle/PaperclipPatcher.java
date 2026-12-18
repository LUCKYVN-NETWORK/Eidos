package me.stella.eidos.cook.nms.bundle;

import me.stella.eidos.cook.nms.libs.FileDigests;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.List;
import java.util.Objects;

/**
 * Runs Paperclip/Leaper in {@code -Dpaperclip.patchonly=true} mode, verifies the extracted server binary's
 * SHA-256 digest against {@link VersionListEntry}, and copies it to the output target.
 */
public final class PaperclipPatcher {

    private PaperclipPatcher() {
    }

    /**
     * Extracts and verifies the patched server JAR from {@code bundle} into {@code target}.
     */
    public static void cook(String javaExecutable,
                            Path bundle,
                            VersionListEntry entry,
                            Path instanceDir,
                            Path target) throws IOException, InterruptedException {
        Objects.requireNonNull(javaExecutable, "javaExecutable cannot be null");
        Objects.requireNonNull(bundle, "bundle cannot be null");
        Objects.requireNonNull(entry, "entry cannot be null");
        Objects.requireNonNull(instanceDir, "instanceDir cannot be null");
        Objects.requireNonNull(target, "target cannot be null");

        Files.createDirectories(instanceDir);
        List<String> command = List.of(javaExecutable, "-Dpaperclip.patchonly=true", "-jar", bundle.toString());
        System.out.println("[cook-nms] " + bundle.getFileName() + ": starting server instance in " + instanceDir);

        Process process = new ProcessBuilder(command).directory(instanceDir.toFile()).inheritIO().start();
        int exit = process.waitFor();
        if (exit != 0) {
            throw new IllegalStateException(bundle.getFileName() + ": server instance exited with code " + exit);
        }

        Path binary = instanceDir.resolve("versions").resolve(entry.path());
        if (!Files.isRegularFile(binary)) {
            throw new IllegalStateException(bundle.getFileName() + ": expected binary not found at " + binary);
        }
        String actual = FileDigests.sha256(binary);
        if (!entry.sha256().equalsIgnoreCase(actual)) {
            throw new IllegalStateException(bundle.getFileName() + ": checksum mismatch for " + binary);
        }
        Files.createDirectories(target.toAbsolutePath().getParent());
        Files.copy(binary, target, StandardCopyOption.REPLACE_EXISTING);
        System.out.println("[cook-nms] " + bundle.getFileName() + ": cooked " + entry.id() + " -> " + target);
    }
}
