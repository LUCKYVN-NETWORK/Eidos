package me.stella.eidos.nms.common.contract;

import me.stella.eidos.platform.bridge.ItemNbtBridge;
import me.stella.eidos.platform.bridge.SoundAssetSource;

import java.util.List;
import java.util.Objects;
import java.util.function.Supplier;

/**
 * Everything a version module supplies to
 * {@link me.stella.eidos.nms.common.bridge.ComposedPlatformBridge}: its identity and one implementation
 * of each packet facet, all compiled against that version's server jar.
 *
 * @param missingBindings reports reflective members (metadata accessors, private constructors, channel
 *                        fields) that could not be resolved on the running server; empty when complete
 */
public record VersionBindings(
        int protocolKey,
        String targetVersion,
        EntityPackets entities,
        BundleCodec bundles,
        HudPackets hud,
        WorldPackets world,
        EffectPackets effects,
        ConnectionAccess connections,
        ItemNbtBridge itemNbt,
        SoundAssetSource soundAssets,
        Supplier<List<String>> missingBindings
) {
    public VersionBindings {
        Objects.requireNonNull(targetVersion, "targetVersion");
        Objects.requireNonNull(entities, "entities");
        Objects.requireNonNull(bundles, "bundles");
        Objects.requireNonNull(hud, "hud");
        Objects.requireNonNull(world, "world");
        Objects.requireNonNull(effects, "effects");
        Objects.requireNonNull(connections, "connections");
        Objects.requireNonNull(itemNbt, "itemNbt");
        Objects.requireNonNull(soundAssets, "soundAssets");
        Objects.requireNonNull(missingBindings, "missingBindings");
    }

    /** Backwards-compatible constructor without an explicit {@link SoundAssetSource}. */
    public VersionBindings(
            int protocolKey,
            String targetVersion,
            EntityPackets entities,
            BundleCodec bundles,
            HudPackets hud,
            WorldPackets world,
            EffectPackets effects,
            ConnectionAccess connections,
            ItemNbtBridge itemNbt,
            Supplier<List<String>> missingBindings
    ) {
        this(protocolKey, targetVersion, entities, bundles, hud, world, effects,
                connections, itemNbt, SoundAssetSource.NONE, missingBindings);
    }
}
