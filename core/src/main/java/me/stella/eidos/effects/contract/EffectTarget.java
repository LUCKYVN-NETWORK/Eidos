package me.stella.eidos.effects.contract;

import org.jetbrains.annotations.Nullable;

import java.util.Collection;
import java.util.Objects;
import java.util.UUID;

/**
 * Target selector for effect distribution.
 */
public sealed interface EffectTarget permits EffectTarget.Area, EffectTarget.Players {

    record Area(UUID worldId, double x, double y, double z, double radius) implements EffectTarget {
        public Area {
            Objects.requireNonNull(worldId, "worldId cannot be null");
        }
    }

    record Players(Collection<UUID> playerIds, @Nullable UUID worldId) implements EffectTarget {
        public Players {
            Objects.requireNonNull(playerIds, "playerIds cannot be null");
        }

        public Players(Collection<UUID> playerIds) {
            this(playerIds, null);
        }
    }
}
