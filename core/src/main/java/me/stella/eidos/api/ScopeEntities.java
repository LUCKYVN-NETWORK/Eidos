package me.stella.eidos.api;

import me.stella.eidos.runtime.entity.VirtualArmorStandEntity;
import me.stella.eidos.runtime.entity.VirtualDisplayEntity;
import me.stella.eidos.runtime.entity.VirtualEntity;
import me.stella.eidos.runtime.entity.VirtualItemEntity;
import me.stella.eidos.runtime.model.ArmorStandState;
import me.stella.eidos.runtime.model.EntityPosition;
import me.stella.eidos.runtime.model.TextAppearance;
import org.bukkit.Material;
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

    /** Item display context used when none is given ({@code FIXED}). */
    int DEFAULT_ITEM_DISPLAY_CONTEXT = 8;

    /** @throws IllegalStateException if the scope is closed or Eidos is shutting down */
    VirtualArmorStandEntity createArmorStand(EntityPosition position, ArmorStandState state);

    /** @throws IllegalStateException if the scope is closed or Eidos is shutting down */
    VirtualDisplayEntity createTextDisplay(EntityPosition position, TextAppearance text);

    /**
     * @param blockData block state string such as {@code lever[face=floor]}, or {@code null} for the default state
     * @throws IllegalStateException if the scope is closed or Eidos is shutting down
     */
    VirtualDisplayEntity createBlockDisplay(EntityPosition position, Material block, @Nullable String blockData);

    /** Like {@link #createItemDisplay(EntityPosition, ItemStack, int)} with {@link #DEFAULT_ITEM_DISPLAY_CONTEXT}. */
    default VirtualDisplayEntity createItemDisplay(EntityPosition position, ItemStack item) {
        return createItemDisplay(position, item, DEFAULT_ITEM_DISPLAY_CONTEXT);
    }

    /**
     * @param itemDisplayContext ordinal of the client's item display transform (0 none, 8 fixed)
     * @throws IllegalStateException if the scope is closed or Eidos is shutting down
     */
    VirtualDisplayEntity createItemDisplay(EntityPosition position, ItemStack item, int itemDisplayContext);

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

    /** Live entities owned by this scope. */
    int count();
}
