package me.stella.eidos.nms.v1_21_4;

import me.stella.eidos.nms.common.bridge.ComposedPlatformBridge;
import me.stella.eidos.nms.common.contract.VersionBindings;
import me.stella.eidos.platform.bridge.SoundAssetSource;
import me.stella.eidos.nms.v1_21_4.codec.ItemNbt2104;
import me.stella.eidos.nms.v1_21_4.metadata.MetadataBindings2104;
import me.stella.eidos.nms.v1_21_4.network.Connections2104;
import me.stella.eidos.nms.v1_21_4.packet.BundleCodec2104;
import me.stella.eidos.nms.v1_21_4.packet.EffectPackets2104;
import me.stella.eidos.nms.v1_21_4.packet.EntityPackets2104;
import me.stella.eidos.nms.v1_21_4.packet.HudPackets2104;
import me.stella.eidos.nms.v1_21_4.packet.WorldPackets2104;

import java.util.ArrayList;
import java.util.List;

/**
 * Minecraft 1.21.4 (and compatible 1.21.5-1.21.7) Paper/Leaf NMS bridge. Every NMS reference used at
 * runtime is compiled against the 1.21.4 server jar in this module; packet sequencing comes from the shared
 * composed layer.
 */
public final class PaperBridge2104 extends ComposedPlatformBridge {

    public PaperBridge2104() {
        super(new VersionBindings(
                2104,
                "1.21.4",
                new EntityPackets2104(),
                new BundleCodec2104(),
                new HudPackets2104(),
                new WorldPackets2104(),
                new EffectPackets2104(),
                new Connections2104(),
                new ItemNbt2104(),
                SoundAssetSource.classpath(PaperBridge2104.class, "1.21.4", "sfx/vanilla.esdx", "sfx/vanilla.eswb"),
                PaperBridge2104::missingBindings
        ));
    }

    private static List<String> missingBindings() {
        List<String> missing = new ArrayList<>(MetadataBindings2104.missing());
        missing.addAll(EntityPackets2104.missing());
        return missing;
    }
}
