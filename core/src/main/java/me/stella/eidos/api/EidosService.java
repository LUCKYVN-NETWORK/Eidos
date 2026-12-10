package me.stella.eidos.api;

import me.stella.eidos.data.contract.ComponentLookup;
import me.stella.eidos.effects.particle.ParticleDispatcher;
import me.stella.eidos.effects.sound.SoundDispatcher;
import me.stella.eidos.execution.contract.EidosExecutor;
import me.stella.eidos.platform.bridge.HudPacketBridge;
import me.stella.eidos.platform.bridge.ItemNbtBridge;
import me.stella.eidos.platform.bridge.PlatformBridge;
import me.stella.eidos.platform.bridge.PlatformCapabilities;
import me.stella.eidos.platform.bridge.PlatformVersion;
import me.stella.eidos.platform.bridge.WorldPacketBridge;
import me.stella.eidos.platform.network.PacketFrame;
import me.stella.eidos.platform.spatial.PlayerSpatialIndex;
import org.bukkit.plugin.Plugin;

import java.util.UUID;

/**
 * Primary public service contract exposed by Eidos to consuming LuckyVN core plugins.
 */
public interface EidosService {

    EidosExecutor executor();

    SoundDispatcher sounds();

    ParticleDispatcher particles();

    PlayerSpatialIndex spatialIndex();

    PacketFrame openPacketFrame();

    /** Read-only view of the registered components; register through {@link EidosScope#register}. */
    ComponentLookup components();

    PlatformVersion platformVersion();

    PlatformBridge bridge();

    default HudPacketBridge hudBridge() {
        return bridge();
    }

    default WorldPacketBridge worldBridge() {
        return bridge();
    }

    default ItemNbtBridge itemNbtBridge() {
        return bridge();
    }

    default PlatformCapabilities capabilities() {
        return bridge().capabilities();
    }

    boolean isRunning();

    /**
     * The scope that owns what {@code owner} creates in this runtime; see {@link EidosScope}. Returns the same
     * scope until it closes, which happens automatically when {@code owner} starts disabling. After a manual
     * {@link EidosScope#close()} of a still-enabled plugin, a fresh scope is returned; if the previous scope is
     * still closing, this waits (bounded) for it to finish first.
     *
     * @throws IllegalStateException when the runtime is shutting down, or when {@code owner} was disabled and
     *                               its scope closed: call this in {@code onEnable} and release resources in
     *                               {@link EidosScope#onClose} hooks, never in {@code onDisable}
     */
    EidosScope scope(Plugin owner);

    /** Stops {@code viewer} from seeing any virtual entity, whichever scope owns it. */
    void setGlobalViewerBlacklisted(UUID viewer, boolean blacklisted);

    boolean isGlobalViewerBlacklisted(UUID viewer);

    /** Live virtual entities across all scopes and Eidos itself. */
    int activeEntityCount();
}
