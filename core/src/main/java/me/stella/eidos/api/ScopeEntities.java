package me.stella.eidos.api;

import me.stella.eidos.runtime.entity.VirtualArmorStandEntity;
import me.stella.eidos.runtime.entity.VirtualDisplayEntity;
import me.stella.eidos.runtime.entity.VirtualEntity;
import me.stella.eidos.runtime.entity.VirtualItemEntity;
import me.stella.eidos.runtime.model.ArmorStandState;
import me.stella.eidos.runtime.model.EntityPosition;
import me.stella.eidos.runtime.model.TextAppearance;
import net.kyori.adventure.text.Component;
import org.bukkit.Material;
import org.bukkit.entity.ItemDisplay;
import org.bukkit.inventory.ItemStack;
import org.jetbrains.annotations.Nullable;

/**
 * Creates virtual entities owned by one {@link EidosScope}. An entity created here belongs to the scope from the
 * moment it exists and is destroyed, for every viewer, when the scope closes. Content is fixed before the entity
 * becomes visible, so its first spawn already carries it.
 * <p>
 * Creation is safe against a concurrent {@link EidosScope#close()}: each call either returns an entity that the
 * close will destroy, or throws {@link IllegalStateException} and leaves nothing behind.
 */
public interface ScopeEntities {

    /**
     * Creates an armor stand with {@link ArmorStandState#DEFAULT} (invisible marker stand, no base plate, no
     * gravity). See {@link #createArmorStand(EntityPosition, ArmorStandState)}.
     *
     * @param position where it spawns, not null
     * @return the new entity
     * @throws IllegalStateException if the scope is closed or Eidos is shutting down
     * @throws NullPointerException  if {@code position} is null
     */
    default VirtualArmorStandEntity createArmorStand(EntityPosition position) {
        return createArmorStand(position, ArmorStandState.DEFAULT);
    }

    /**
     * Creates an armor stand. Nobody sees it until a viewer is added with
     * {@link VirtualEntity#addViewer(java.util.UUID)}; then the viewers that pass the visibility rules (see
     * {@link VirtualEntity}) receive its spawn.
     * <p>
     * Threading: any thread; nothing is sent from the calling thread.
     * <p>
     * Lifecycle: owned by this scope; destroyed for every viewer when the scope closes, or earlier with
     * {@link VirtualEntity#destroy()}.
     *
     * @param position where it spawns, not null
     * @param state    initial armor stand state, not null
     * @return the new entity
     * @throws IllegalStateException if the scope is closed or Eidos is shutting down (nothing is left behind)
     * @throws NullPointerException  if an argument is null
     */
    VirtualArmorStandEntity createArmorStand(EntityPosition position, ArmorStandState state);

    /**
     * Creates a text display with the defaults of {@link TextAppearance#of(Component)}. See
     * {@link #createTextDisplay(EntityPosition, TextAppearance)}.
     *
     * @param position where it spawns, not null
     * @param text     the text to show, not null
     * @return the new entity
     * @throws IllegalStateException if the scope is closed or Eidos is shutting down
     * @throws NullPointerException  if an argument is null
     */
    default VirtualDisplayEntity createTextDisplay(EntityPosition position, Component text) {
        return createTextDisplay(position, TextAppearance.of(text));
    }

    /**
     * Creates a text display. Visibility, threading and lifecycle as for {@link #createArmorStand}. Viewers need
     * a 1.19.4 or newer client.
     *
     * @param position where it spawns, not null
     * @param text     initial text and style, not null
     * @return the new entity
     * @throws IllegalStateException if the scope is closed or Eidos is shutting down
     * @throws NullPointerException  if an argument is null
     */
    VirtualDisplayEntity createTextDisplay(EntityPosition position, TextAppearance text);

    /**
     * Creates a block display using {@code block}'s default block state. See
     * {@link #createBlockDisplay(EntityPosition, Material, String)}.
     *
     * @param position where it spawns, not null
     * @param block    the block to show, not null
     * @return the new entity
     * @throws IllegalStateException if the scope is closed or Eidos is shutting down
     * @throws NullPointerException  if an argument is null
     */
    default VirtualDisplayEntity createBlockDisplay(EntityPosition position, Material block) {
        return createBlockDisplay(position, block, null);
    }

    /**
     * Creates a block display. Visibility, threading and lifecycle as for {@link #createTextDisplay}.
     *
     * @param position  where it spawns, not null
     * @param block     the block to show, not null
     * @param blockData block state string in the Bukkit block data format, for example
     *                  {@code lever[face=floor]} or {@code minecraft:oak_stairs[half=top]}, or {@code null} for
     *                  {@code block}'s default state. When given it wins over {@code block}. It is not validated when
     *                  the entity is created; it is parsed when the entity is built for a viewer, so a malformed
     *                  string can leave the entity invisible instead of throwing here.
     * @return the new entity
     * @throws IllegalStateException if the scope is closed or Eidos is shutting down
     * @throws NullPointerException  if {@code position} or {@code block} is null
     */
    VirtualDisplayEntity createBlockDisplay(EntityPosition position, Material block, @Nullable String blockData);

    /**
     * Like {@link #createItemDisplay(EntityPosition, ItemStack, ItemDisplay.ItemDisplayTransform)} with
     * {@code FIXED}, the vanilla default.
     *
     * @param position where it spawns, not null
     * @param item     the item to show, not null; it is copied
     * @return the new entity
     * @throws IllegalStateException if the scope is closed or Eidos is shutting down
     */
    default VirtualDisplayEntity createItemDisplay(EntityPosition position, ItemStack item) {
        return createItemDisplay(position, item, ItemDisplay.ItemDisplayTransform.FIXED);
    }

    /**
     * Creates an item display. Visibility, threading and lifecycle as for {@link #createTextDisplay}.
     *
     * @param position  where it spawns, not null
     * @param item      the item to show, not null; it is copied
     * @param transform how the client renders the item, as for a vanilla item display, not null
     * @return the new entity
     * @throws IllegalStateException if the scope is closed or Eidos is shutting down
     * @throws NullPointerException  if an argument is null
     */
    VirtualDisplayEntity createItemDisplay(EntityPosition position, ItemStack item, ItemDisplay.ItemDisplayTransform transform);

    /**
     * Creates a dropped-item entity without gravity. See {@link #createItem(EntityPosition, ItemStack, boolean)}.
     *
     * @param position where it spawns, not null
     * @param item     the item, not null; it is copied
     * @return the new entity
     * @throws IllegalStateException if the scope is closed or Eidos is shutting down
     */
    default VirtualItemEntity createItem(EntityPosition position, ItemStack item) {
        return createItem(position, item, false);
    }

    /**
     * Creates a dropped-item entity. Visibility, threading and lifecycle as for {@link #createArmorStand}.
     *
     * @param position where it spawns, not null
     * @param item     the item, not null; it is copied
     * @param gravity  whether the client lets it fall
     * @return the new entity
     * @throws IllegalStateException if the scope is closed or Eidos is shutting down
     * @throws NullPointerException  if {@code item} is null
     */
    VirtualItemEntity createItem(EntityPosition position, ItemStack item, boolean gravity);

    /**
     * Transfers an entity that Eidos itself created (owned by {@link ScopeId#RUNTIME}) to this scope, so closing
     * the scope destroys it. This is the only way to give a scope an entity it did not create. Adopting an
     * entity this scope already owns returns it unchanged.
     * <p>
     * Threading: any thread. Lifecycle: from now on this scope owns the entity.
     *
     * @param entity an entity created by Eidos, not null
     * @return {@code entity}
     * @throws IllegalArgumentException if another scope owns it or it is not an Eidos entity
     * @throws IllegalStateException    if it is destroyed or this scope is closed; a failed adoption leaves the
     *                                  entity with its previous owner
     */
    <E extends VirtualEntity> E adopt(E entity);

    /**
     * Hands an entity this scope owns to {@code target}, typically another plugin's scope. From then on closing
     * {@code target} destroys it and closing this scope does not. Transferring to this scope itself returns the
     * entity unchanged. Safe to call while either scope is closing: the entity ends up owned by exactly one
     * scope, or destroyed, never by nobody.
     * <p>
     * Threading: any thread. Lifecycle: the entity keeps its viewers and state; only the owner changes.
     *
     * @param entity the entity to hand over, owned by this scope, not null
     * @param target the scope that takes ownership, from {@code EidosService.scope(otherPlugin)}, not null
     * @return {@code entity}
     * @throws IllegalArgumentException if this scope does not own the entity, or either argument is not from Eidos
     * @throws IllegalStateException    if the entity is destroyed, or {@code target} is closed; the entity then
     *                                  stays with this scope (and is destroyed if this scope closed meanwhile)
     */
    <E extends VirtualEntity> E transfer(E entity, EidosScope target);

    /**
     * Destroys every entity this scope owns and keeps the scope open, so it can create new ones. Viewers get
     * one batched remove packet each. Entities created concurrently with this call may survive it; they stay
     * owned by the scope.
     * <p>
     * Threading: any thread. Lifecycle: the scope stays open; closing it later still destroys whatever it owns
     * then.
     *
     * @return the number of entities destroyed
     */
    int destroyAll();

    /**
     * Number of live entities owned by this scope.
     *
     * @return the live entity count of this scope
     */
    int count();
}
