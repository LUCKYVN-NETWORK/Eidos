package me.stella.eidos.effects.particle;

import me.stella.eidos.effects.contract.EffectDispatcher;
import org.bukkit.Location;
import org.bukkit.Particle;

import java.util.Collection;
import java.util.Collections;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

/**
 * Public API for packet-based particle distribution.
 */
public interface ParticleDispatcher extends EffectDispatcher<ParticleRequest> {

    default CompletableFuture<Integer> dispense(Location location, Particle particle, int amount, double viewDistance) {
        return dispense(location, new ParticleRequest(particle, 0.0f, 0.0f, 0.0f, 0.02f, amount), viewDistance);
    }

    default CompletableFuture<Integer> dispense(Location location, ParticleRequest request, double viewDistance) {
        if (location == null || location.getWorld() == null || request == null) {
            return CompletableFuture.completedFuture(0);
        }
        return dispense(location.getWorld().getUID(), location.getX(), location.getY(), location.getZ(),
                request, viewDistance);
    }

    default CompletableFuture<Integer> dispense(UUID worldId, double x, double y, double z,
                                                ParticleRequest request, double viewDistance) {
        if (request == null) {
            return CompletableFuture.completedFuture(0);
        }
        return dispenseBatch(worldId, x, y, z, Collections.singletonList(request), viewDistance);
    }

    default CompletableFuture<Integer> dispenseBatch(Location location, Collection<ParticleRequest> batch, double viewDistance) {
        if (location == null || location.getWorld() == null) {
            return CompletableFuture.completedFuture(0);
        }
        return dispenseBatch(location.getWorld().getUID(), location.getX(), location.getY(), location.getZ(),
                batch, viewDistance);
    }

    CompletableFuture<Integer> dispenseBatch(UUID worldId, double x, double y, double z,
                                             Collection<ParticleRequest> batch, double viewDistance);

    CompletableFuture<Integer> dispenseTo(Collection<UUID> recipients, Collection<PositionedParticle> batch);

    long dispatchedPackets();
}
