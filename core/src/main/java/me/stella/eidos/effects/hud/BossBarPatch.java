package me.stella.eidos.effects.hud;

import net.kyori.adventure.bossbar.BossBar;
import net.kyori.adventure.text.Component;
import org.jetbrains.annotations.Nullable;

import java.util.Objects;
import java.util.Set;
import java.util.UUID;

/**
 * Immutable BossBar packet mutation descriptor.
 */
public record BossBarPatch(
        UUID id,
        Operation operation,
        @Nullable Component name,
        float progress,
        @Nullable BossBar.Color color,
        @Nullable BossBar.Overlay overlay,
        Set<BossBar.Flag> flags
) {

    public enum Operation {
        ADD,
        REMOVE,
        UPDATE_PROGRESS,
        UPDATE_NAME,
        UPDATE_STYLE,
        UPDATE_PROPERTIES
    }

    public BossBarPatch {
        Objects.requireNonNull(id, "id cannot be null");
        Objects.requireNonNull(operation, "operation cannot be null");
        if (Float.isNaN(progress) || progress < 0.0f || progress > 1.0f) {
            progress = Math.max(0.0f, Math.min(1.0f, Float.isNaN(progress) ? 0.0f : progress));
        }
        flags = flags == null || flags.isEmpty() ? Set.of() : Set.copyOf(flags);
        if (operation != Operation.REMOVE) {
            name = name == null ? Component.empty() : name;
            color = color == null ? BossBar.Color.WHITE : color;
            overlay = overlay == null ? BossBar.Overlay.PROGRESS : overlay;
        }
    }

    public static BossBarPatch add(UUID id,
                                   Component name,
                                   float progress,
                                   BossBar.Color color,
                                   BossBar.Overlay overlay,
                                   Set<BossBar.Flag> flags) {
        return new BossBarPatch(id, Operation.ADD, name, progress, color, overlay, flags);
    }

    public static BossBarPatch remove(UUID id) {
        return new BossBarPatch(id, Operation.REMOVE, null, 0.0f, null, null, Set.of());
    }

    public static BossBarPatch updateProgress(UUID id, float progress) {
        return new BossBarPatch(id, Operation.UPDATE_PROGRESS, Component.empty(), progress,
                BossBar.Color.WHITE, BossBar.Overlay.PROGRESS, Set.of());
    }

    public static BossBarPatch updateName(UUID id, Component name) {
        return new BossBarPatch(id, Operation.UPDATE_NAME, name, 0.0f,
                BossBar.Color.WHITE, BossBar.Overlay.PROGRESS, Set.of());
    }
}
