package me.stella.eidos.runtime.entity;

/**
 * Supported virtual entity types, as reported by {@link VirtualEntity#type()}.
 */
public enum VirtualEntityType {
    /** An armor stand; see {@link VirtualArmorStandEntity}. */
    ARMOR_STAND,
    /** A block display; a {@link VirtualDisplayEntity}. Needs a 1.19.4 or newer client. */
    BLOCK_DISPLAY,
    /** An item display; a {@link VirtualDisplayEntity}. Needs a 1.19.4 or newer client. */
    ITEM_DISPLAY,
    /** A text display; a {@link VirtualDisplayEntity}. Needs a 1.19.4 or newer client. */
    TEXT_DISPLAY,
    /** A dropped item; see {@link VirtualItemEntity}. */
    ITEM
}
