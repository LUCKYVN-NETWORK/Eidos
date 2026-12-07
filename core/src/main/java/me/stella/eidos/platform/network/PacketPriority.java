package me.stella.eidos.platform.network;

/**
 * Delivery priority governing backpressure shedding and bandwidth shaping.
 */
public enum PacketPriority {
    /** Lifecycle-critical packets (entity spawn, remove, passengers, critical sounds); never shed. */
    CRITICAL,
    /** Gameplay state packets (moves, transforms, metadata, important sounds); chunked and paced under heavy load. */
    NORMAL,
    /** Non-essential visual/audio flair (particles, ambient sounds); shed when connection is backpressured or over budget. */
    COSMETIC
}
