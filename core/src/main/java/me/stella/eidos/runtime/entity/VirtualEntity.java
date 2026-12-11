package me.stella.eidos.runtime.entity;

import me.stella.eidos.runtime.model.EntityPosition;

import java.util.Set;
import java.util.UUID;

/**
 * Packet-backed virtual entity decoupled from Bukkit's native entity lifecycle: it exists only in packets sent
 * to chosen viewers, never in the server's world. Create one through {@code EidosScope#entities()}.
 * <p>
 * <b>Who sees it.</b> A viewer sees the entity only if all of these hold:
 * <ul>
 *     <li>the viewer was added with {@link #addViewer} (a logical viewer);</li>
 *     <li>the entity is {@linkplain #isVisible() visible} and not destroyed;</li>
 *     <li>the viewer is not blacklisted, neither globally ({@code EidosService#setGlobalViewerBlacklisted}) nor
 *     for this entity ({@link #setViewerBlacklisted});</li>
 *     <li>the viewer is online in the same world as the entity;</li>
 *     <li>for display entities, the viewer's client is 1.19.4 or newer;</li>
 *     <li>unless the viewer is {@linkplain #pinViewer pinned}: the viewer's client has the entity's chunk
 *     loaded, the entity is within its horizontal render range, and the entity is within the configured
 *     client view limit (nearest first).</li>
 * </ul>
 * Whether a logical viewer actually has it rendered is {@link #renderedViewers()}; it changes as players move.
 * <p>
 * <b>What is sent.</b> Changes made through the setters are not sent from the calling thread. Without an open
 * {@code PacketFrame} they leave with a shared drain at the end of the tick (changes made on the main thread)
 * or within about 50 ms (other threads), one bundle per viewer. Inside an open frame on the calling thread, a
 * change to an entity that already has rendered viewers joins the frame. Equal values are suppressed: setting
 * the position or state to what it already is sends nothing.
 * <p>
 * Threading: every method is safe from any thread. Lifecycle: after {@link #destroy()}, or when the owning
 * scope closes, the entity is removed for its viewers and every setter becomes a silent no-op; getters keep
 * returning the last values. Null arguments throw {@link NullPointerException}.
 */
public interface VirtualEntity {

    /**
     * The entity id clients know this entity by; allocated by Eidos and never colliding with real entities.
     *
     * @return the protocol entity id
     */
    int entityId();

    /**
     * The UUID clients know this entity by.
     *
     * @return a random UUID, fixed for the entity's life
     */
    UUID entityUuid();

    /**
     * What kind of entity this is.
     *
     * @return the type, fixed for the entity's life
     */
    VirtualEntityType type();

    /**
     * The current position.
     *
     * @return an immutable position
     */
    EntityPosition position();

    /**
     * Moves the entity. Viewers that already see it get a relative move or teleport at the next flush; viewer
     * render ranges are re-evaluated. Moving to the current position sends nothing. Moving to another world
     * despawns it for viewers in the old world and spawns it for viewers in the new one.
     *
     * @param position the new position, not null
     * @throws NullPointerException if {@code position} is null
     */
    void setPosition(EntityPosition position);

    /**
     * Like {@link #setPosition}, but re-evaluates which viewers see the entity only once it has moved
     * {@link AbstractVirtualEntity#RERANK_DISTANCE 2 blocks} horizontally from where they were last evaluated
     * (ideal for animations around fixed viewers); a smaller move leaves visibility as it is. The move itself
     * is sent to current viewers as usual.
     *
     * @param position the new position, not null
     * @throws NullPointerException if {@code position} is null
     */
    void setPositionFast(EntityPosition position);

    /**
     * Horizontal distance in blocks beyond which this entity is not sent to a viewer, overriding the type
     * range or the global render range (in vanilla mode it is still limited by the viewer's send view distance);
     * {@code 0} when the type or global range applies. Pinned viewers ignore the range.
     *
     * @return the override in blocks, or {@code 0} for none
     */
    double renderRange();

    /**
     * Overrides the render range for this entity. Zero, a negative value or NaN restores the type or global
     * range; {@link Double#POSITIVE_INFINITY} means never out of range. Re-evaluates the logical viewers.
     *
     * @param blocks horizontal distance in blocks
     */
    void setRenderRange(double blocks);

    /**
     * Whether viewers can currently see the entity at all: shown, not locked hidden, and not destroyed.
     *
     * @return {@code true} if {@link #setVisible} is on, the visibility is not locked, and it is not destroyed
     */
    boolean isVisible();

    /**
     * Shows or hides the entity for all viewers; hidden viewers keep their logical registration. Has no
     * visible effect while visibility is {@linkplain #lockVisibility() locked}.
     *
     * @param visible {@code true} to show
     */
    void setVisible(boolean visible);

    /**
     * Hides the entity for all viewers regardless of {@link #setVisible}, until {@link #unlockVisibility()}.
     * Use it to keep an entity hidden while a different system toggles {@code setVisible}.
     */
    void lockVisibility();

    /** Lifts {@link #lockVisibility()}; the entity shows again if {@link #setVisible} is on. */
    void unlockVisibility();

    /**
     * Makes {@code playerId} a logical viewer. If the player passes the visibility rules above, the entity is
     * spawned for them (now or as soon as they are online, in range and have the chunk). Adding a viewer twice
     * does nothing.
     *
     * @param playerId the player's UUID, not null
     * @throws NullPointerException if {@code playerId} is null
     */
    void addViewer(UUID playerId);

    /**
     * Removes {@code playerId} as a logical viewer and despawns the entity for them. Also clears the player's
     * pin and per-entity blacklist entry for this entity.
     *
     * @param playerId the player's UUID, not null
     * @throws NullPointerException if {@code playerId} is null
     */
    void removeViewer(UUID playerId);

    /**
     * Players added with {@link #addViewer}, whether or not they currently see the entity.
     *
     * @return an immutable snapshot
     */
    Set<UUID> logicalViewers();

    /**
     * Players the entity is currently spawned for.
     *
     * @return an immutable snapshot; a subset of {@link #logicalViewers()}
     */
    Set<UUID> renderedViewers();

    /**
     * Exempts {@code playerId} from the chunk, render range and client view limit checks, so the entity stays
     * spawned for them wherever they are in the same world. The viewer must still be a logical viewer, not
     * blacklisted, and in the entity's world.
     *
     * @param playerId the player's UUID, not null
     * @throws NullPointerException if {@code playerId} is null
     */
    void pinViewer(UUID playerId);

    /**
     * Ends {@link #pinViewer} for {@code playerId}; normal range rules apply again.
     *
     * @param playerId the player's UUID, not null
     * @throws NullPointerException if {@code playerId} is null
     */
    void unpinViewer(UUID playerId);

    /**
     * Hides this entity from {@code playerId} (or lifts that) without touching other viewers or the global
     * blacklist. Cleared by {@link #removeViewer}.
     *
     * @param playerId    the player's UUID, not null
     * @param blacklisted {@code true} to hide it from that player
     * @throws NullPointerException if {@code playerId} is null
     */
    void setViewerBlacklisted(UUID playerId, boolean blacklisted);

    /**
     * Whether the entity was destroyed, by {@link #destroy()} or by its scope closing.
     *
     * @return {@code true} once destroyed; it never becomes usable again
     */
    boolean isDestroyed();

    /**
     * Destroys the entity: one remove is sent to each viewer that has it rendered (batched with other removals
     * of the same flush), all viewer state is dropped, and the entity leaves its scope's count. Idempotent.
     * <p>
     * Lifecycle: the owning scope also destroys it at close; calling this earlier is the way to release it
     * sooner.
     */
    void destroy();
}
