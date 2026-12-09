package me.stella.eidos.nms.common.compose;

import me.stella.eidos.nms.common.contract.HudPackets;
import net.kyori.adventure.title.Title;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * Version-neutral HUD sequences: title ordering and timing, and the world-border geometry used for
 * screen tinting.
 */
public final class HudComposer {

    static final double TINT_BORDER_SIZE = 20_000_000.0d;
    static final int TINT_WARNING_TIME = 15;
    static final int MAX_TINT_INTENSITY = 10;

    private final HudPackets hud;
    private final BundleComposer bundles;

    public HudComposer(HudPackets hud, BundleComposer bundles) {
        this.hud = Objects.requireNonNull(hud, "hud");
        this.bundles = Objects.requireNonNull(bundles, "bundles");
    }

    /**
     * Times (when set), subtitle, then title, as one bundle.
     */
    public List<Object> title(@Nullable Title title) {
        if (title == null) {
            return List.of();
        }
        List<Object> packets = new ArrayList<>(3);
        Title.Times times = title.times();
        if (times != null) {
            packets.add(hud.titleTimes(
                    toTicks(times.fadeIn().toMillis()),
                    toTicks(times.stay().toMillis()),
                    toTicks(times.fadeOut().toMillis())
            ));
        }
        packets.add(hud.subtitle(title.subtitle()));
        packets.add(hud.title(title.title()));
        return bundles.chunk(packets, 3);
    }

    /**
     * @param intensity clamped to {@code [0, 10]}; {@code 10} tints the whole screen
     */
    public Object screenTint(double centerX, double centerZ, int intensity) {
        int clamped = Math.max(0, Math.min(MAX_TINT_INTENSITY, intensity));
        int warningBlocks = (int) (TINT_BORDER_SIZE * (clamped / (double) MAX_TINT_INTENSITY));
        return hud.initializeBorder(centerX, centerZ, TINT_BORDER_SIZE, warningBlocks, TINT_WARNING_TIME);
    }

    static int toTicks(long millis) {
        return (int) Math.max(0L, millis / 50L);
    }
}
