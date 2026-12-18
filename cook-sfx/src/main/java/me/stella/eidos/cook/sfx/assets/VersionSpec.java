package me.stella.eidos.cook.sfx.assets;

import me.stella.eidos.effects.sfx.dictionary.ClientSoundMirror;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Properties;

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
}
