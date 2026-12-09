package me.stella.eidos.platform.bridge;

/**
 * Runtime capabilities advertised by the active {@link PlatformBridge}. {@code folia} is always {@code false}:
 * Eidos supports Paper only, and the component remains for source compatibility.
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

    /** @deprecated Eidos does not support Folia; no bridge advertises this. Scheduled for removal. */
    @Deprecated(forRemoval = true)
    public static final PlatformCapabilities FULL_FOLIA =
            new PlatformCapabilities(true, true, true, true, true, true);
}
