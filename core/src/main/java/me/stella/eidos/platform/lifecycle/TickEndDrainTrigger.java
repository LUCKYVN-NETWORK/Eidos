package me.stella.eidos.platform.lifecycle;

import com.destroystokyo.paper.event.server.ServerTickEndEvent;
import me.stella.eidos.effects.sfx.runtime.PacketSfxDispatcher;
import me.stella.eidos.runtime.tracking.VirtualEntityManager;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.jetbrains.annotations.Nullable;

import java.util.Objects;

/**
 * Single shared tick-end hook: starts the entity drain for everything the main thread changed during the tick
 * and triggers async SFX tick advancement without blocking the main thread.
 */
public final class TickEndDrainTrigger implements Listener {

    private final VirtualEntityManager entities;
    private final @Nullable PacketSfxDispatcher sfxDispatcher;

    public TickEndDrainTrigger(VirtualEntityManager entities) {
        this(entities, null);
    }

    public TickEndDrainTrigger(VirtualEntityManager entities, @Nullable PacketSfxDispatcher sfxDispatcher) {
        this.entities = Objects.requireNonNull(entities, "entities");
        this.sfxDispatcher = sfxDispatcher;
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onTickEnd(ServerTickEndEvent event) {
        entities.onTickEnd();
        if (sfxDispatcher != null) {
            sfxDispatcher.onTickEnd();
        }
    }
}
