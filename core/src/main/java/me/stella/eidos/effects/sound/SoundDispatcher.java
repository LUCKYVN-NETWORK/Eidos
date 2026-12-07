package me.stella.eidos.effects.sound;

import me.stella.eidos.effects.contract.EffectDispatcher;
import org.bukkit.Location;
import org.bukkit.Sound;
import org.bukkit.SoundCategory;
import org.bukkit.World;

import java.util.Collection;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

/**
 * Public API for packet-based sound distribution.
 */
public interface SoundDispatcher extends EffectDispatcher<SoundRequest> {

    default void dispense(Location location, Sound sound, float volume, float pitch, double range) {
        dispense(location, sound, SoundCategory.MASTER, volume, pitch, range, SoundPriority.IMPORTANT);
    }

    default void dispense(Location location, Sound sound, SoundCategory category,
                          float volume, float pitch, double range, SoundPriority priority) {
        if (location == null || sound == null || range <= 0.0d) {
            return;
        }
        World world = location.getWorld();
        if (world == null) {
            return;
        }
        dispense(world.getUID(), location.getX(), location.getY(), location.getZ(),
                SoundRequest.of(sound, category, volume, pitch, priority), range);
    }

    void dispense(UUID worldId, double x, double y, double z, SoundRequest request, double range);

    default void dispenseBatch(Location location, Collection<SoundRequest> requests, double range) {
        if (location == null || location.getWorld() == null || requests == null || requests.isEmpty() || range <= 0.0d) {
            return;
        }
        UUID worldId = location.getWorld().getUID();
        double x = location.getX(), y = location.getY(), z = location.getZ();
        for (SoundRequest request : requests) {
            if (request != null) {
                dispense(worldId, x, y, z, request, range);
            }
        }
    }

    CompletableFuture<Integer> dispenseTo(Collection<UUID> recipients, UUID worldId,
                                          double x, double y, double z, SoundRequest request);

    default CompletableFuture<Integer> dispenseTo(Collection<UUID> recipients, Location location, SoundRequest request) {
        Objects.requireNonNull(request, "request cannot be null");
        if (location == null || location.getWorld() == null) {
            return CompletableFuture.completedFuture(0);
        }
        return dispenseTo(recipients, location.getWorld().getUID(),
                location.getX(), location.getY(), location.getZ(), request);
    }

    void flushNow();

    void forgetPlayer(UUID playerId);

    int pendingCount();

    long dispatchedPackets();

    long droppedByCap();

    long droppedByCooldown();

    long droppedByBudget();
}
