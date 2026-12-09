package me.stella.eidos.nms.common.contract;

import me.stella.eidos.effects.hud.BossBarPatch;
import net.kyori.adventure.text.Component;
import org.bukkit.World;
import org.jetbrains.annotations.Nullable;

/**
 * Single-packet HUD and world-border constructors implemented per version.
 */
public interface HudPackets {

    Object actionBar(Component text);

    Object titleTimes(int fadeInTicks, int stayTicks, int fadeOutTicks);

    Object subtitle(Component text);

    Object title(Component text);

    Object clearTitles(boolean resetTimes);

    Object bossBar(BossBarPatch patch);

    /**
     * Initializes a client-only world border used for screen tinting.
     */
    Object initializeBorder(double centerX, double centerZ, double size, int warningBlocks, int warningTime);

    /**
     * Restores the real border of {@code world}.
     */
    @Nullable
    Object restoreBorder(World world);
}
