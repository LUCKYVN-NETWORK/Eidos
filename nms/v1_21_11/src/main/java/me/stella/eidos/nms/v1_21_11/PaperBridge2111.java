package me.stella.eidos.nms.v1_21_11;

import me.stella.eidos.nms.common.bridge.ComposedPlatformBridge;
import me.stella.eidos.nms.common.contract.VersionBindings;
import me.stella.eidos.platform.bridge.SoundAssetSource;
import me.stella.eidos.nms.v1_21_11.codec.ItemNbt2111;
import me.stella.eidos.nms.v1_21_11.metadata.MetadataBindings2111;
import me.stella.eidos.nms.v1_21_11.network.Connections2111;
import me.stella.eidos.nms.v1_21_11.packet.BundleCodec2111;
import me.stella.eidos.nms.v1_21_11.packet.EffectPackets2111;
import me.stella.eidos.nms.v1_21_11.packet.EntityPackets2111;
import me.stella.eidos.nms.v1_21_11.packet.HudPackets2111;
import me.stella.eidos.nms.v1_21_11.packet.WorldPackets2111;

import java.util.ArrayList;
import java.util.List;

/**
 * Minecraft 1.21.11+ Paper/Leaf NMS bridge. Every NMS reference used at runtime is compiled against the
 * 1.21.11 server jar in this module; packet sequencing comes from the shared composed layer.
 */
public final class PaperBridge2111 extends ComposedPlatformBridge {

    public PaperBridge2111() {
        super(bindings());
    }

    /** Facets for 1.21.11. */
    public static VersionBindings bindings() {
        return new VersionBindings(
                2111,
                "1.21.11",
                new EntityPackets2111(),
                new BundleCodec2111(),
                new HudPackets2111(),
                new WorldPackets2111(),
                new EffectPackets2111(),
                new Connections2111(),
                new ItemNbt2111(),
                SoundAssetSource.classpath(PaperBridge2111.class, "1.21.11", "sfx/vanilla.esdx", "sfx/vanilla.eswb"),
                PaperBridge2111::missingBindings
        );
    }

    private static List<String> missingBindings() {
        List<String> missing = new ArrayList<>(MetadataBindings2111.missing());
        missing.addAll(EntityPackets2111.missing());
        return missing;
    }
}
