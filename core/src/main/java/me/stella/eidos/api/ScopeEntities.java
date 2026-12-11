package me.stella.eidos.api;

import me.stella.eidos.runtime.entity.VirtualArmorStandEntity;
import me.stella.eidos.runtime.entity.VirtualDisplayEntity;
import me.stella.eidos.runtime.entity.VirtualEntity;
import me.stella.eidos.runtime.entity.VirtualItemEntity;
import me.stella.eidos.runtime.model.ArmorStandState;
import me.stella.eidos.runtime.model.EntityPosition;
import me.stella.eidos.runtime.model.TextAppearance;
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

    /** @throws IllegalStateException if the scope is closed or Eidos is shutting down */
    VirtualArmorStandEntity createArmorStand(EntityPosition position, ArmorStandState state);

    /** @throws IllegalStateException if the scope is closed or Eidos is shutting down */
    VirtualDisplayEntity createTextDisplay(EntityPosition position, TextAppearance text);

    /**
     * @param blockData block state string such as {@code lever[face=floor]}, or {@code null} for the default state
     * @throws IllegalStateException if the scope is closed or Eidos is shutting down
     */
    VirtualDisplayEntity createBlockDisplay(EntityPosition position, Material block, @Nullable String blockData);

    /** Like {@link #createItemDisplay(EntityPosition, ItemStack, ItemDisplay.ItemDisplayTransform)} with {@code FIXED}, the vanilla default. */
    default VirtualDisplayEntity createItemDisplay(EntityPosition position, ItemStack item) {
        return createItemDisplay(position, item, ItemDisplay.ItemDisplayTransform.FIXED);
    }

    /**
     * @param transform how the client renders the item, as for a vanilla item display
     * @throws IllegalStateException if the scope is closed or Eidos is shutting down
     */
    VirtualDisplayEntity createItemDisplay(EntityPosition position, ItemStack item, ItemDisplay.ItemDisplayTransform transform);

    /**
     * Creates a dropped-item entity without gravity.
     *
     * @throws IllegalStateException if the scope is closed or Eidos is shutting down
     */
    default VirtualItemEntity createItem(EntityPosition position, ItemStack item) {
        return createItem(position, item, false);
    }

    /** @throws IllegalStateException if the scope is closed or Eidos is shutting down */
    VirtualItemEntity createItem(EntityPosition position, ItemStack item, boolean gravity);

    /**
     * Transfers an entity that Eidos itself created (owned by {@link ScopeId#RUNTIME}) to this scope, so closing
     * the scope destroys it. This is the only way to give a scope an entity it did not create. Adopting an
     * entity this scope already owns returns it unchanged.
     *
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
     *
     * @param target the scope that takes ownership, from {@code EidosService.scope(otherPlugin)}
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
     *
     * @return the number of entities destroyed
     */
    int destroyAll();

    /** Live entities owned by this scope. */
    int count();
}
