package me.stella.eidos.cook.sfx.assets;

import me.stella.eidos.effects.sfx.dictionary.ClientSoundMirror;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Properties;
import java.util.Set;

/**
 * Pinned Minecraft client asset index metadata and client gain behavior for one cooked target version.
 */
public record VersionSpec(
        String mcVersion,
        String indexId,
        String indexSha1,
        ClientSoundMirror.GainModel gainModel
) {

    public VersionSpec {
        Objects.requireNonNull(mcVersion, "mcVersion cannot be null");
        Objects.requireNonNull(indexId, "indexId cannot be null");
        Objects.requireNonNull(indexSha1, "indexSha1 cannot be null");
        Objects.requireNonNull(gainModel, "gainModel cannot be null");
    }

    /**
     * Loads all configured {@link VersionSpec} entries from {@code propsFile}.
     */
    public static List<VersionSpec> loadAll(Path propsFile) throws IOException {
        Objects.requireNonNull(propsFile, "propsFile cannot be null");
        if (!Files.isRegularFile(propsFile)) {
            throw new IllegalStateException("Missing versions.properties at " + propsFile);
        }
        Properties props = new Properties();
        try (InputStream in = Files.newInputStream(propsFile)) {
            props.load(in);
        }
        String versionsRaw = props.getProperty("versions", "").trim();
        if (versionsRaw.isEmpty()) {
            return List.of();
        }
        List<VersionSpec> out = new ArrayList<>();
        for (String verRaw : versionsRaw.split(",")) {
            String ver = verRaw.trim();
            if (ver.isEmpty()) {
                continue;
            }
            String indexId = Objects.requireNonNull(props.getProperty(ver + ".indexId"), ver + ".indexId").trim();
            String indexSha1 = Objects.requireNonNull(props.getProperty(ver + ".indexSha1"), ver + ".indexSha1").trim();
            String gainModelName = Objects.requireNonNull(props.getProperty(ver + ".gainModel"), ver + ".gainModel").trim();
            ClientSoundMirror.GainModel gainModel = ClientSoundMirror.GainModel.valueOf(gainModelName);
            out.add(new VersionSpec(ver, indexId, indexSha1, gainModel));
        }
        return out;
    }

    /**
     * Narrows {@code specs} to the versions named in {@code filter}, a comma-separated list such as
     * {@code "1.21.4,1.21.11"}, keeping the configured order. A blank filter keeps every entry.
     *
     * @throws IllegalArgumentException if the filter names no version, or one that is not configured
     */
    public static List<VersionSpec> select(List<VersionSpec> specs, String filter) {
        Objects.requireNonNull(specs, "specs cannot be null");
        Objects.requireNonNull(filter, "filter cannot be null");
        if (filter.isBlank()) {
            return List.copyOf(specs);
        }
        Set<String> wanted = new LinkedHashSet<>();
        for (String part : filter.split(",")) {
            if (!part.isBlank()) {
                wanted.add(part.trim());
            }
        }
        List<VersionSpec> out = specs.stream()
                .filter(s -> wanted.contains(s.mcVersion()))
                .toList();
        Set<String> unknown = new LinkedHashSet<>(wanted);
        out.forEach(s -> unknown.remove(s.mcVersion()));
        if (wanted.isEmpty() || !unknown.isEmpty()) {
            throw new IllegalArgumentException("No configured version matched '"
                    + (unknown.isEmpty() ? filter : String.join(",", unknown)) + "'");
        }
        return out;
    }
}
