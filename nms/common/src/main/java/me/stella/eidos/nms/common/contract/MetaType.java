package me.stella.eidos.nms.common.contract;

/**
 * Logical value type of a {@link MetaField}. Each version maps these to its own serializer and Java
 * representation (for example {@code Vector3f} versus {@code Vector3fc}); callers only ever pass primitives,
 * Adventure components, or Bukkit types.
 */
public enum MetaType {
    BYTE,
    INT,
    FLOAT,
    BOOLEAN,
    /** Three floats (x, y, z). */
    VECTOR3,
    /** Four floats (x, y, z, w). */
    QUATERNION,
    /** Three float angles in degrees (armor stand poses). */
    ROTATIONS,
    /** Adventure {@code Component}. */
    COMPONENT,
    /** Nullable Adventure {@code Component}; absent when {@code null}. */
    OPTIONAL_COMPONENT,
    /** Bukkit {@code ItemStack}; {@code null} encodes as the empty stack. */
    ITEM,
    /** Block state resolved from a Bukkit {@code Material} and optional block data string. */
    BLOCK_STATE,
    /** Item display context id; the version validates it against its own context table. */
    DISPLAY_CONTEXT
}
