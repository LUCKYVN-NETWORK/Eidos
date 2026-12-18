package me.stella.eidos.cook.sfx.assets;

import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Map;
import java.util.Objects;

/**
 * Parses Mojang asset index JSON files into object hash lookups and converts sound paths to asset keys.
 */
public final class AssetIndexReader {

    /**
     * Single entry inside the asset index {@code objects} map.
     */
    public record AssetObject(String hash, long size) {
    }

    private AssetIndexReader() {
    }

    /**
     * Parses UTF-8 Mojang asset index JSON bytes into a lookup keyed by asset path.
     */
    @SuppressWarnings("unchecked")
    public static Map<String, AssetObject> parse(byte[] jsonBytes) {
        Objects.requireNonNull(jsonBytes, "jsonBytes cannot be null");
        Map<String, Object> root = (Map<String, Object>) MinimalJson.parse(
                new String(jsonBytes, StandardCharsets.UTF_8));
        Map<String, Object> objects = (Map<String, Object>) root.get("objects");
        Map<String, AssetObject> out = new HashMap<>(objects.size() * 2);
        for (Map.Entry<String, Object> e : objects.entrySet()) {
            Map<String, Object> val = (Map<String, Object>) e.getValue();
            String hash = String.valueOf(val.get("hash"));
            long size = ((Number) val.get("size")).longValue();
            out.put(e.getKey(), new AssetObject(hash, size));
        }
        return out;
    }

    /**
     * Converts a Minecraft sound resource name into its {@code <namespace>/sounds/<path>.ogg} asset key.
     */
    public static String toAssetObjectKey(String soundPath) {
        Objects.requireNonNull(soundPath, "soundPath cannot be null");
        String normalized = soundPath.trim();
        String ns = "minecraft";
        String rel = normalized;
        int colon = normalized.indexOf(':');
        if (colon >= 0) {
            ns = normalized.substring(0, colon);
            rel = normalized.substring(colon + 1);
        }
        return ns + "/sounds/" + rel + ".ogg";
    }
}
