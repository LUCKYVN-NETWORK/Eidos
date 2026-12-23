package me.stella.eidos.cook.nms.bundle;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.Objects;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * Reads the Java version a Paperclip/Leaper bundle needs; its launcher exits at once on an older one.
 */
public final class BundleJavaVersion {

    private static final Pattern JAVA_VERSION = Pattern.compile("\"java_version\"\\s*:\\s*(\\d{1,4})");

    private BundleJavaVersion() {
    }

    /**
     * Returns the {@code java_version} of the bundle's {@code version.json}, or 0 when it names none.
     */
    public static int required(Path bundle) throws IOException {
        Objects.requireNonNull(bundle, "bundle cannot be null");
        try (ZipFile zip = new ZipFile(bundle.toFile())) {
            ZipEntry json = zip.getEntry("version.json");
            if (json == null) {
                return 0;
            }
            try (InputStream in = zip.getInputStream(json)) {
                Matcher matcher = JAVA_VERSION.matcher(new String(in.readAllBytes(), StandardCharsets.UTF_8));
                return matcher.find() ? Integer.parseInt(matcher.group(1)) : 0;
            }
        }
    }
}
