package me.stella.eidos.platform.bridge;

import me.stella.eidos.effects.hud.BossBarPatch;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.title.Title;
import org.bukkit.World;
import org.jetbrains.annotations.Nullable;

import java.util.List;

/**
 * Packet construction facet for Adventure HUDs (ActionBar, Title, BossBar) and WorldBorder screen tinting.
 */
public interface HudPacketBridge {

    @Nullable
    default Object createActionBarPacket(Component text) {
        return null;
    }

    default List<Object> createTitlePackets(Title title) {
        return List.of();
    }

    @Nullable
    default Object createClearTitlePacket(boolean resetTimes) {
        return null;
    }

    @Nullable
    default Object createBossBarPacket(BossBarPatch patch) {
        return null;
    }

    @Nullable
    default Object createScreenTintPacket(double centerX, double centerZ, int intensity) {
        return null;
    }

    @Nullable
    default Object createBorderRevertPacket(World world) {
        return null;
    }
}
