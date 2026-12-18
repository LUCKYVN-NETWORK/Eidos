package me.stella.eidos.cook.sfx.assets;

import me.stella.eidos.effects.sfx.dictionary.ClientSoundMirror;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;

/**
 * Parses Minecraft {@code sounds.json} manifests directly into {@link ClientSoundMirror.SoundEventDef}
 * graphs for deterministic variant resolution.
 */
public final class SoundsManifestParser {

    private SoundsManifestParser() {
    }

    /**
     * Parses UTF-8 {@code sounds.json} bytes into a canonically sorted map keyed by namespaced event key.
     */
    @SuppressWarnings("unchecked")
    public static Map<String, ClientSoundMirror.SoundEventDef> parse(byte[] soundsJsonBytes) {
        Objects.requireNonNull(soundsJsonBytes, "soundsJsonBytes cannot be null");
        Map<String, Object> root = (Map<String, Object>) MinimalJson.parse(
                new String(soundsJsonBytes, StandardCharsets.UTF_8));
        Map<String, ClientSoundMirror.SoundEventDef> out = new TreeMap<>();
        for (Map.Entry<String, Object> e : root.entrySet()) {
            String key = e.getKey().indexOf(':') >= 0 ? e.getKey() : "minecraft:" + e.getKey();
            Map<String, Object> obj = (Map<String, Object>) e.getValue();
            String subtitle = obj.get("subtitle") instanceof String s ? s : null;
            List<Object> rawSounds = (List<Object>) obj.get("sounds");
            List<ClientSoundMirror.SoundEntry> entries = new ArrayList<>();
            if (rawSounds != null) {
                for (Object item : rawSounds) {
                    if (item instanceof String s) {
                        entries.add(new ClientSoundMirror.SoundEntry(
                                s, 1.0f, 1.0f, 1, ClientSoundMirror.EntryType.FILE, false, false, 16));
                    } else if (item instanceof Map<?, ?> m) {
                        String name = String.valueOf(m.get("name"));
                        String typeStr = m.get("type") instanceof String ts ? ts : "file";
                        ClientSoundMirror.EntryType type = "event".equalsIgnoreCase(typeStr)
                                ? ClientSoundMirror.EntryType.EVENT
                                : ClientSoundMirror.EntryType.FILE;
                        if (type == ClientSoundMirror.EntryType.EVENT && name.indexOf(':') < 0) {
                            name = "minecraft:" + name;
                        }
                        float vol = m.get("volume") instanceof Number n ? n.floatValue() : 1.0f;
                        float pitch = m.get("pitch") instanceof Number n ? n.floatValue() : 1.0f;
                        int weight = m.get("weight") instanceof Number n ? n.intValue() : 1;
                        boolean stream = Boolean.TRUE.equals(m.get("stream"));
                        boolean preload = Boolean.TRUE.equals(m.get("preload"));
                        int atten = m.get("attenuation_distance") instanceof Number n ? n.intValue() : 16;
                        entries.add(new ClientSoundMirror.SoundEntry(
                                name, vol, pitch, weight, type, stream, preload, atten));
                    }
                }
            }
            out.put(key, new ClientSoundMirror.SoundEventDef(key, entries, subtitle));
        }
        return out;
    }
}
