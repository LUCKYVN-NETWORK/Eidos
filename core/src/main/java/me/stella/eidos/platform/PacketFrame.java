package me.stella.eidos.platform;

/**
 * Scoped packet coalescing frame. Closing the frame submits all recorded packets for bundled delivery.
 */
public interface PacketFrame extends AutoCloseable {

    PacketFrame NOOP = () -> { };

    @Override
    void close();
}
