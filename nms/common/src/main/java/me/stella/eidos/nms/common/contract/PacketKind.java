package me.stella.eidos.nms.common.contract;

/**
 * Version-neutral classification of a packet, used for wire-size estimates and traffic shaping.
 */
public enum PacketKind {
    BUNDLE,
    ADD_ENTITY,
    POSITION_SYNC,
    RELATIVE_MOVE,
    HEAD_ROTATION,
    REMOVE_ENTITIES,
    METADATA,
    MOTION,
    PASSENGERS,
    EQUIPMENT,
    ATTRIBUTES,
    SOUND,
    PARTICLE,
    HUD_TEXT,
    BOSS_BAR,
    WORLD_BORDER,
    BLOCK_UPDATE,
    OTHER
}
