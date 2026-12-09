package me.stella.eidos.platform.lifecycle;

import com.destroystokyo.paper.event.server.ServerTickEndEvent;
import me.stella.eidos.runtime.tracking.VirtualEntityManager;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;

import java.util.Objects;

/**
 * Single shared tick-end hook: starts the entity drain for everything the main thread changed during the tick,
 * so a loop of entity changes within one tick leaves in one drain instead of straddling two.
 */
public final class TickEndDrainTrigger implements Listener {

    private final VirtualEntityManager entities;

    public TickEndDrainTrigger(VirtualEntityManager entities) {
        this.entities = Objects.requireNonNull(entities, "entities");
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onTickEnd(ServerTickEndEvent event) {
        entities.onTickEnd();
    }
}
