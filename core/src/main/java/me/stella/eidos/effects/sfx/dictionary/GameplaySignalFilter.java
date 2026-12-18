package me.stella.eidos.effects.sfx.dictionary;

import org.jetbrains.annotations.ApiStatus;

import java.util.Locale;
import java.util.Set;

/**
 * Curated gameplay-signal deny filter and subtitle ranking penalty so distracting vanilla mob calls,
 * combat cues, explosions, and music tracks do not hijack synthesized SFX fitting.
 */
@ApiStatus.Internal
public final class GameplaySignalFilter {

    /**
     * Exact curated deny tokens matching Minecraft sound event keys and asset paths.
     */
    public static final Set<String> DENIED_TOKENS = Set.of(
            "creeper",
            "tnt",
            "warden",
            "raid",
            "totem",
            "elytra",
            "elder_guardian",
            "wither",
            "ender_dragon",
            "ghast",
            "zombie",
            "skeleton",
            "spider",
            "enderman",
            "blaze",
            "villager",
            "pillager",
            "ravager",
            "music",
            "music_disc"
    );

    private GameplaySignalFilter() {
    }

    /**
     * Returns {@code true} if {@code eventKeyOrPath} belongs to the gameplay-signal deny list.
     */
    public static boolean isDenied(@SuppressWarnings("SameParameterValue") String eventKeyOrPath) {
        if (eventKeyOrPath == null || eventKeyOrPath.isBlank()) {
            return false;
        }
        String lower = eventKeyOrPath.toLowerCase(Locale.ROOT);
        int colon = lower.indexOf(':');
        if (colon >= 0) {
            lower = lower.substring(colon + 1);
        }
        String[] dotParts = lower.split("[./]");
        for (String part : dotParts) {
            if (part.isEmpty()) {
                continue;
            }
            if (DENIED_TOKENS.contains(part)) {
                return true;
            }
            // Also catch compound names like zombie_villager, wither_skeleton, cave_spider, music_disc
            String[] underParts = part.split("_");
            if (underParts.length > 1) {
                for (String sub : underParts) {
                    if (DENIED_TOKENS.contains(sub)) {
                        return true;
                    }
                }
            }
        }
        return false;
    }

    /**
     * Returns {@code true} if {@code eventKey} or {@code soundPath} represents a music track or record.
     */
    public static boolean isMusic(String eventKey, String soundPath) {
        return isMusicIdentifier(eventKey) || isMusicIdentifier(soundPath);
    }

    private static boolean isMusicIdentifier(String key) {
        if (key == null || key.isBlank()) {
            return false;
        }
        String lower = key.toLowerCase(Locale.ROOT);
        int colon = lower.indexOf(':');
        if (colon >= 0) {
            lower = lower.substring(colon + 1);
        }
        return lower.startsWith("music.")
                || lower.startsWith("music/")
                || lower.startsWith("music_disc.")
                || lower.startsWith("records/")
                || lower.contains("/music/");
    }

    /**
     * Score penalty factor in {@code [0, 1]} subtracted from similarity score when an event carries a subtitle.
     */
    public static double subtitleScoreMultiplier(boolean hasSubtitle, float subtitlePenalty) {
        if (!hasSubtitle || !(subtitlePenalty > 0.0f)) {
            return 1.0d;
        }
        double clamped = Math.max(0.0d, Math.min(0.95d, subtitlePenalty));
        return 1.0d - clamped;
    }
}
