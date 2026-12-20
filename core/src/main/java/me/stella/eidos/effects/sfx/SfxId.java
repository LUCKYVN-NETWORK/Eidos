package me.stella.eidos.effects.sfx;

import org.jetbrains.annotations.ApiStatus;

import java.nio.file.Path;
import java.util.Locale;
import java.util.Objects;

/**
 * Normalized, namespaced identifier for a synthesized SFX sequence, such as {@code eidos:combat/sword_slash}
 * or {@code myplugin:boss_roar}.
 * <p>
 * Shared sequences loaded from Eidos's own {@code sfx/} folder use {@value #SHARED_NAMESPACE} as their
 * namespace. Sequences loaded through a plugin scope use that plugin's normalized scope name so scopes never
 * collide or unregister one another's sounds.
 *
 * @param namespace lowercase namespace matching {@code [a-z0-9_.-]+}
 * @param path      lowercase slash-separated path matching {@code [a-z0-9_./-]+}
 */
@ApiStatus.Experimental
public record SfxId(String namespace, String path) implements Comparable<SfxId> {

    /** Namespace reserved for sequences loaded from Eidos's shared directory. */
    public static final String SHARED_NAMESPACE = "eidos";

    public SfxId {
        namespace = normalizeNamespace(Objects.requireNonNull(namespace, "namespace cannot be null"));
        path = normalizePath(Objects.requireNonNull(path, "path cannot be null"));
    }

    /**
     * Creates an identifier in the shared {@value #SHARED_NAMESPACE} namespace.
     *
     * @param path relative path or name (with or without audio extension), not null or blank
     * @return the normalized shared identifier
     */
    public static SfxId shared(String path) {
        return new SfxId(SHARED_NAMESPACE, stripAudioExtension(path));
    }

    /**
     * Creates an identifier in the given namespace.
     *
     * @param namespace namespace (typically the owning plugin name), not null or blank
     * @param path      relative path or name (with or without audio extension), not null or blank
     * @return the normalized identifier
     */
    public static SfxId of(String namespace, String path) {
        return new SfxId(namespace, stripAudioExtension(path));
    }

    /**
     * Parses {@code raw} in {@code namespace:path} form, defaulting to {@value #SHARED_NAMESPACE} when no colon
     * is present.
     *
     * @param raw identifier string, not null or blank
     * @return the normalized identifier
     * @throws IllegalArgumentException if {@code raw} is blank or contains invalid characters
     * @throws NullPointerException     if {@code raw} is null
     */
    public static SfxId parse(String raw) {
        Objects.requireNonNull(raw, "raw cannot be null");
        String trimmed = raw.trim();
        if (trimmed.isEmpty()) {
            throw new IllegalArgumentException("SFX id cannot be blank");
        }
        int colon = trimmed.indexOf(':');
        if (colon < 0) {
            return shared(trimmed);
        }
        if (trimmed.indexOf(':', colon + 1) >= 0) {
            throw new IllegalArgumentException("SFX id contains multiple colons: " + raw);
        }
        return of(trimmed.substring(0, colon), trimmed.substring(colon + 1));
    }

    /**
     * Derives an identifier from a file's path relative to a base directory, stripping its audio extension.
     *
     * @param namespace target namespace, not null or blank
     * @param root      base directory containing {@code file}, not null
     * @param file      audio file inside {@code root}, not null
     * @return the normalized identifier
     */
    public static SfxId fromRelativePath(String namespace, Path root, Path file) {
        Objects.requireNonNull(root, "root cannot be null");
        Objects.requireNonNull(file, "file cannot be null");
        Path normalizedRoot = root.toAbsolutePath().normalize();
        Path normalizedFile = file.toAbsolutePath().normalize();
        if (!normalizedFile.startsWith(normalizedRoot)) {
            throw new IllegalArgumentException("File " + normalizedFile + " is not inside " + normalizedRoot);
        }
        Path relative = normalizedRoot.relativize(normalizedFile);
        return of(namespace, relative.toString());
    }

    /**
     * Derives an identifier from a single file's name, stripping its audio extension.
     *
     * @param namespace target namespace, not null or blank
     * @param file      audio file, not null
     * @return the normalized identifier
     */
    public static SfxId fromFileName(String namespace, Path file) {
        Objects.requireNonNull(file, "file cannot be null");
        Path fileName = file.getFileName();
        if (fileName == null) {
            throw new IllegalArgumentException("File has no filename: " + file);
        }
        return of(namespace, fileName.toString());
    }

    /**
     * Canonical {@code namespace:path} string form.
     *
     * @return the canonical identifier string
     */
    public String value() {
        return namespace + ':' + path;
    }

    @Override
    public int compareTo(SfxId other) {
        int ns = namespace.compareTo(other.namespace);
        return ns != 0 ? ns : path.compareTo(other.path);
    }

    @Override
    public String toString() {
        return value();
    }

    private static String stripAudioExtension(String raw) {
        Objects.requireNonNull(raw, "path cannot be null");
        String lower = raw.trim().toLowerCase(Locale.ROOT);
        if (lower.endsWith(".wav") || lower.endsWith(".mp3") || lower.endsWith(".ogg")) {
            return raw.trim().substring(0, raw.trim().length() - 4);
        }
        return raw;
    }

    private static String normalizeNamespace(String raw) {
        String s = raw.trim().toLowerCase(Locale.ROOT).replace(' ', '_');
        if (s.isEmpty()) {
            throw new IllegalArgumentException("SFX namespace cannot be blank");
        }
        StringBuilder out = new StringBuilder(s.length());
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if ((c >= 'a' && c <= 'z') || (c >= '0' && c <= '9') || c == '_' || c == '.' || c == '-') {
                out.append(c);
            } else {
                out.append('_');
            }
        }
        String normalized = out.toString();
        if (normalized.equals(".") || normalized.equals("..")) {
            throw new IllegalArgumentException("Invalid SFX namespace: " + raw);
        }
        return normalized;
    }

    private static String normalizePath(String raw) {
        String cleaned = raw.trim().replace('\\', '/').toLowerCase(Locale.ROOT);
        while (cleaned.startsWith("/")) {
            cleaned = cleaned.substring(1);
        }
        while (cleaned.endsWith("/")) {
            cleaned = cleaned.substring(0, cleaned.length() - 1);
        }
        if (cleaned.isEmpty()) {
            throw new IllegalArgumentException("SFX path cannot be blank");
        }
        String[] parts = cleaned.split("/");
        StringBuilder out = new StringBuilder(cleaned.length());
        for (String part : parts) {
            if (part.isEmpty() || part.equals(".") || part.equals("..")) {
                throw new IllegalArgumentException("Invalid path segment in SFX id: " + raw);
            }
            if (!out.isEmpty()) {
                out.append('/');
            }
            boolean lastWasUnderscore = false;
            for (int i = 0; i < part.length(); i++) {
                char c = part.charAt(i);
                if (Character.isWhitespace(c)) {
                    if (!lastWasUnderscore) {
                        out.append('_');
                        lastWasUnderscore = true;
                    }
                } else if ((c >= 'a' && c <= 'z') || (c >= '0' && c <= '9')
                        || c == '_' || c == '.' || c == '-') {
                    out.append(c);
                    lastWasUnderscore = (c == '_');
                } else {
                    throw new IllegalArgumentException("Unsupported character '" + c + "' in SFX path: " + raw);
                }
            }
        }
        return out.toString();
    }
}
