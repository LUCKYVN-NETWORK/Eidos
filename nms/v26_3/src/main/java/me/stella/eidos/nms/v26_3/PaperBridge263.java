package me.stella.eidos.nms.v26_3;

import me.stella.eidos.nms.common.bridge.ComposedPlatformBridge;
import me.stella.eidos.nms.common.contract.VersionBindings;
import me.stella.eidos.platform.bridge.SoundAssetSource;
import me.stella.eidos.nms.v26_3.codec.ItemNbt263;
import me.stella.eidos.nms.v26_3.metadata.MetadataBindings263;
import me.stella.eidos.nms.v26_3.network.Connections263;
import me.stella.eidos.nms.v26_3.packet.BundleCodec263;
import me.stella.eidos.nms.v26_3.packet.EffectPackets263;
import me.stella.eidos.nms.v26_3.packet.EntityPackets263;
import me.stella.eidos.nms.v26_3.packet.HudPackets263;
import me.stella.eidos.nms.v26_3.packet.WorldPackets263;

import java.util.ArrayList;
import java.util.List;

/**
 * Minecraft 26.3+ Paper/Leaf NMS bridge. Every NMS reference used at runtime is compiled against the
 * 26.3 server jar in this module; packet sequencing comes from the shared composed layer.
 */
public final class PaperBridge263 extends ComposedPlatformBridge {

    public PaperBridge263() {
        super(bindings());
    }

    /** Facets for 26.3. */
    public static VersionBindings bindings() {
        return new VersionBindings(
                300,
                "26.3",
                new EntityPackets263(),
                new BundleCodec263(),
                new HudPackets263(),
                new WorldPackets263(),
                new EffectPackets263(),
                new Connections263(),
                new ItemNbt263(),
                SoundAssetSource.classpath(PaperBridge263.class, "26.3", "sfx/vanilla.esdx", "sfx/vanilla.eswb"),
                PaperBridge263::missingBindings
        );
    }

    private static List<String> missingBindings() {
        List<String> missing = new ArrayList<>(MetadataBindings263.missing());
        missing.addAll(EntityPackets263.missing());
        return missing;
    }
}
