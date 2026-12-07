package me.stella.eidos.platform.bridge;

/**
 * Runtime capabilities advertised by the active {@link PlatformBridge}.
 */
public record PlatformCapabilities(
        boolean mojangMapped,
        boolean folia,
        boolean channelBackpressure,
        boolean hudPackets,
        boolean worldPackets,
        boolean itemNbtCodec
) {
    public static final PlatformCapabilities FULL_PAPER =
            new PlatformCapabilities(true, false, true, true, true, true);

    public static final PlatformCapabilities FULL_FOLIA =
            new PlatformCapabilities(true, true, true, true, true, true);
}
