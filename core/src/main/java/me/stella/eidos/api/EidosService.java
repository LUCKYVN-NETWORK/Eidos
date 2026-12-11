package me.stella.eidos.api;

import me.stella.eidos.data.registry.ComponentRegistry;
import me.stella.eidos.effects.particle.ParticleDispatcher;
import me.stella.eidos.effects.sound.SoundDispatcher;
import me.stella.eidos.platform.bridge.PlatformBridge;
import me.stella.eidos.platform.bridge.PlatformCapabilities;
import me.stella.eidos.platform.bridge.PlatformVersion;
import me.stella.eidos.platform.network.PacketFrame;
import me.stella.eidos.platform.spatial.PlayerLocator;
import me.stella.eidos.runtime.tracking.VirtualEntityManager;
import org.bukkit.plugin.Plugin;

/**
 * Primary public service contract exposed by Eidos to consuming LuckyVN core plugins.
 */
public interface EidosService {

    VirtualEntityManager entities();

    SoundDispatcher sounds();

    ParticleDispatcher particles();

    PlayerLocator players();

    PacketFrame openPacketFrame();

    ComponentRegistry components();

    PlatformVersion platformVersion();

    PlatformBridge bridge();

    default PlatformCapabilities capabilities() {
        return bridge().capabilities();
    }

    boolean isRunning();

    /**
     * The scope that owns what {@code owner} creates in this runtime; see {@link EidosScope}. Returns the same
     * scope until it closes, which happens automatically when {@code owner} starts disabling.
     *
     * @throws IllegalStateException when the runtime is shutting down
     */
    EidosScope scope(Plugin owner);

    /** Like {@link #scope(Plugin)}, by plugin name; for code that has no Plugin instance (and for tests). */
    EidosScope scope(String owner);
}
