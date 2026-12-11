package me.stella.eidos.platform.bridge;

/**
 * Runtime capabilities advertised by the active {@link PlatformBridge}. {@code folia} is always {@code false}:
 * Eidos supports Paper only, and the component remains for source compatibility.
 *
 * @param mojangMapped        whether the bridge runs against Mojang-mapped server classes
 * @param folia               always {@code false}; Folia is not supported
 * @param channelBackpressure whether the bridge can read channel writability and pending outbound bytes, which
 *                            Eidos uses to shed cosmetic packets on congested connections
 * @param hudPackets          whether title, action-bar and boss-bar packets can be built
 * @param worldPackets        whether world packets (such as fake block updates) can be built
 * @param itemNbtCodec        whether item stacks can be encoded to and decoded from NBT
 */
public record PlatformCapabilities(
        boolean mojangMapped,
        boolean folia,
        boolean channelBackpressure,
        boolean hudPackets,
        boolean worldPackets,
        boolean itemNbtCodec
) {
    /** What both supported Paper bridges advertise: everything on, no Folia. */
    public static final PlatformCapabilities FULL_PAPER =
            new PlatformCapabilities(true, false, true, true, true, true);

    /** @deprecated Eidos does not support Folia; no bridge advertises this. Scheduled for removal. */
    @Deprecated(forRemoval = true)
    public static final PlatformCapabilities FULL_FOLIA =
            new PlatformCapabilities(true, true, true, true, true, true);
}
