package me.stella.eidos.platform.network;

/**
 * A scope that groups packets so each viewer receives them in one send. Open one with
 * {@code EidosService#openPacketFrame()} and close it with try-with-resources; closing submits everything
 * recorded for delivery, at most one send per viewer (more only for very large payloads).
 * <p>
 * What joins a frame: entity updates (moves and metadata changes) of entities that already have rendered
 * viewers, entity destroys, and particles dispensed through {@code ParticleDispatcher} on the same thread.
 * Sounds never join a frame; they have their own 50 ms flush. Eidos builds title, action-bar and boss-bar
 * packets in the platform bridge but sends none itself, so frames carry no HUD packets.
 * <p>
 * Thread rules: a frame is thread-local. It collects only what the opening thread does while it is open; work
 * on other threads (including tasks the frame body starts) is not in it. It must be closed on the thread that
 * opened it, so use try-with-resources. {@code openPacketFrame()} on a thread that already has a frame open
 * returns a no-op frame, and only the outermost frame submits when closed. Do not block on a particle future
 * inside an open frame: it completes only after the frame closes.
 * <p>
 * Lifecycle: the caller owns the frame; closing twice is harmless. A frame that is never closed never sends.
 */
public interface PacketFrame extends AutoCloseable {

    /** A frame that records and sends nothing; returned for a nested {@code openPacketFrame()}. */
    PacketFrame NOOP = () -> { };

    /**
     * Ends the frame and hands what it recorded to the virtual lane for building and delivery, without waiting
     * for it. If the lane refuses the frame (Eidos is shutting down) its packets are not sent. Must be called on
     * the thread that opened the frame.
     */
    @Override
    void close();
}
