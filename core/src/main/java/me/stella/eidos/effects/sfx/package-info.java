/**
 * Asynchronous Fourier-compiled Minecraft SFX synthesis and playback: {@link me.stella.eidos.effects.sfx.SfxDispatcher}
 * from {@code EidosService#sfx()}, {@link me.stella.eidos.api.ScopeSfx} from {@code EidosScope#sfx()},
 * {@link me.stella.eidos.effects.sfx.SfxId} identifiers, and immutable {@link me.stella.eidos.effects.sfx.SfxRequest}s.
 * <p>
 * <b>Status: Experimental.</b> APIs, synthesis quality, and runtime behavior may change in future releases.
 * <p>
 * Parameters and return values are non-null unless annotated {@code @Nullable}.
 * <p>
 * Audio files ({@code .wav}, {@code .mp3}, {@code .ogg} Vorbis) are decoded and transformed off the main thread
 * into vanilla instrument sequences and delivered as at most one coalesced bundle per viewer per tick across
 * all active playbacks. Area playbacks ({@code dispense}) are fire-and-forget; targeted playbacks
 * ({@code dispenseTo}) return a {@code CompletableFuture<Integer>} counting distinct online recipients the
 * playback started for.
 *
 * <h2>Example</h2>
 * <pre>{@code
 * EidosScope scope = eidos.scope(plugin);
 *
 * // Load audio files asynchronously into this plugin's namespace (auto-unregistered on disable).
 * scope.sfx().loadDirectory(plugin.getDataFolder().toPath().resolve("sfx"))
 *         .thenAccept(report -> {
 *             SfxId slashId = scope.sfx().id("sword_slash");
 *             if (eidos.sfx().has(slashId)) {
 *                 SfxRequest slash = SfxRequest.of(slashId)
 *                         .withVolume(0.9f)
 *                         .withPriority(SoundPriority.IMPORTANT);
 *                 scope.sfx().dispense(world, 10, 64, 10, slash, 16);
 *             }
 *         });
 *
 * // Play a shared sequence from plugins/Eidos/sfx/ directly to one player.
 * CompletableFuture<Integer> started =
 *         eidos.sfx().dispenseTo(playerId, SfxRequest.of("eidos:ui_chime"));
 *
 * // Pick up newly added files without a restart (newest first, skipping already registered ids).
 * eidos.sfx().loadNew();
 * }</pre>
 */
@ApiStatus.Experimental
package me.stella.eidos.effects.sfx;

import org.jetbrains.annotations.ApiStatus;
