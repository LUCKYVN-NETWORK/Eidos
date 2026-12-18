package me.stella.eidos.cook.nms.bundle;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.Objects;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * Parsed entry from a Paperclip/Leaper bundle's {@code META-INF/versions.list} descriptor.
 */
public record VersionListEntry(String sha256, String id, String path) {

    private static final String VERSIONS_LIST = "META-INF/versions.list";

    public VersionListEntry {
        Objects.requireNonNull(sha256, "sha256 cannot be null");
        Objects.requireNonNull(id, "id cannot be null");
        Objects.requireNonNull(path, "path cannot be null");
    }

    /**
     * Returns the base JAR file name of the target server binary.
     */
    public String fileName() {
        return Path.of(path).getFileName().toString();
    }

    /**
     * Reads {@code META-INF/versions.list} from {@code jar}, or returns {@code null} when the JAR
     * is already an extracted binary rather than a Paperclip bundle.
     */
    public static VersionListEntry readFrom(Path jar) throws IOException {
        Objects.requireNonNull(jar, "jar cannot be null");
        try (ZipFile zip = new ZipFile(jar.toFile())) {
            ZipEntry list = zip.getEntry(VERSIONS_LIST);
            if (list == null) {
                return null;
            }
            try (InputStream in = zip.getInputStream(list)) {
                for (String line : new String(in.readAllBytes(), StandardCharsets.UTF_8).split("\\R")) {
                    String[] parts = line.trim().split("\t");
                    if (parts.length == 3) {
                        return new VersionListEntry(parts[0], parts[1], parts[2]);
                    }
                }
            }
        }
        throw new IllegalStateException(jar + ": malformed " + VERSIONS_LIST);
    }
}
