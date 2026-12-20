package me.stella.eidos.api;

import me.stella.eidos.data.contract.ComponentLookup;
import me.stella.eidos.effects.particle.ParticleDispatcher;
import me.stella.eidos.effects.sfx.SfxDispatcher;
import me.stella.eidos.effects.sound.SoundDispatcher;
import me.stella.eidos.platform.bridge.PlatformBridge;
import me.stella.eidos.platform.bridge.PlatformCapabilities;
import me.stella.eidos.platform.bridge.PlatformVersion;
import me.stella.eidos.platform.network.PacketFrame;
import me.stella.eidos.platform.spatial.PlayerLocator;
import org.bukkit.plugin.Plugin;
import org.jetbrains.annotations.ApiStatus;

import java.util.UUID;

/**
 * The Eidos service a plugin receives from Eidos: entry point to scopes, sound and particle dispatch, packet
 * frames and player positions.
 * <p>
 * Everything a plugin creates and must clean up (tasks, virtual entities, component registrations) goes through
 * its {@link EidosScope}, obtained with {@link #scope(Plugin)}. The other members are shared services that need
 * no cleanup.
 * <p>
 * Threading: unless a member says otherwise it may be called from any thread. Lifecycle: after Eidos shuts down
 * the dispatchers do nothing (their futures complete with {@code 0}), {@link #scope(Plugin)} throws and
 * {@link #isRunning()} is {@code false}.
 */
public interface EidosService {

    /**
     * Sound dispatch to players near a point or to chosen players.
     *
     * @return the shared dispatcher
     */
    SoundDispatcher sounds();

    /**
     * Synthesized SFX playback and lookup for compiled audio files.
     * <p>
     * <b>Experimental:</b> synthesized SFX APIs and behavior may change in future releases.
     * <p>
     * Threading: any thread; never blocks. Lifecycle: shared sequences and playbacks started here run until
     * completion or Eidos shutdown; use {@link EidosScope#sfx()} for plugin-owned SFX.
     *
     * @return the shared SFX dispatcher
     */
    @ApiStatus.Experimental
    SfxDispatcher sfx();

    /**
     * Particle dispatch to players near a point or to chosen players. Particles dispensed on a thread that has
     * a {@linkplain #openPacketFrame() packet frame} open join that frame.
     *
     * @return the shared dispatcher
     */
    ParticleDispatcher particles();

    /**
     * Read-only, any-thread view of where online players are. Answers come from a snapshot that is at most one
     * refresh period (100 ms by default) stale.
     *
     * @return the shared locator
     */
    PlayerLocator players();

    /**
     * Opens a packet frame on the calling thread. Entity updates for entities that already have rendered
     * viewers, and particles dispensed on this thread while the frame is open, are collected and sent when the
     * frame is closed: at most one send per viewer (more only for very large payloads). Sounds never join a
     * frame. See {@link PacketFrame} for the thread rules.
     * <p>
     * Threading: any thread; the frame belongs to the calling thread and must be closed on it, best with
     * try-with-resources. Lifecycle: the caller owns the frame and must close it; an unclosed frame keeps
     * collecting on that thread and never sends.
     *
     * @return a frame to close, or a no-op frame when one is already open on this thread
     */
    PacketFrame openPacketFrame();

    /**
     * Read-only view of the registered components; register through {@link EidosScope#register}.
     *
     * @return the lookup
     */
    ComponentLookup components();

    /**
     * The server version Eidos is running on.
     *
     * @return the parsed version
     */
    PlatformVersion platformVersion();

    /**
     * The version-specific packet bridge. Packets and connection handles are opaque objects; most plugins never
     * need it.
     *
     * @return the active bridge
     */
    PlatformBridge bridge();

    /**
     * What the active bridge supports; shorthand for {@code bridge().capabilities()}.
     *
     * @return the capabilities
     */
    default PlatformCapabilities capabilities() {
        return bridge().capabilities();
    }

    /**
     * Whether the runtime has started and not yet shut down.
     *
     * @return {@code true} while Eidos accepts work
     */
    boolean isRunning();

    /**
     * Returns the scope that owns what {@code owner} creates in this runtime; see {@link EidosScope}. Returns
     * the same scope until it closes, which happens automatically when {@code owner} starts disabling. After a
     * manual {@link EidosScope#close()} of a still-enabled plugin, a fresh scope is returned; if the previous
     * scope is still closing, this waits (bounded) for it to finish first.
     * <p>
     * Threading: any thread; may block briefly while a previous scope of the same plugin name finishes closing.
     * <p>
     * Lifecycle: the plugin owns the scope; Eidos closes it on {@code PluginDisableEvent}, which runs before the
     * plugin's {@code onDisable}.
     *
     * @param owner the plugin that will own the scope, not null; scopes are matched by plugin name
     * @return the plugin's open scope
     * @throws IllegalStateException if the runtime is shutting down, or if this very {@code owner} instance was
     *                               disabled and its scope closed: call this in {@code onEnable}, keep the
     *                               scope, and release resources in {@link EidosScope#onClose} hooks, never in
     *                               {@code onDisable}
     * @throws NullPointerException  if {@code owner} is null
     */
    EidosScope scope(Plugin owner);

    /**
     * Stops {@code viewer} from seeing any virtual entity, whichever scope owns it, or lifts that again. The
     * entities are despawned for the viewer at the next render pass and reappear when the flag is lifted.
     * <p>
     * Threading: any thread.
     * <p>
     * Lifecycle: not tied to a scope. The flag is forgotten when the player disconnects.
     *
     * @param viewer      the player's UUID, not null
     * @param blacklisted {@code true} to hide all virtual entities from the player
     * @throws NullPointerException if {@code viewer} is null
     */
    void setGlobalViewerBlacklisted(UUID viewer, boolean blacklisted);

    /**
     * Whether {@link #setGlobalViewerBlacklisted} currently hides entities from {@code viewer}.
     *
     * @param viewer the player's UUID
     * @return {@code true} if the viewer is blacklisted; {@code false} for {@code null}
     */
    boolean isGlobalViewerBlacklisted(UUID viewer);

    /**
     * Number of live (not destroyed) virtual entities across all scopes and Eidos itself.
     *
     * @return the live entity count
     */
    int activeEntityCount();
}
