package me.stella.eidos.platform.lifecycle;

import me.stella.eidos.data.registry.ComponentRegistry;
import me.stella.eidos.execution.contract.EngineExecutor;
import me.stella.eidos.runtime.tracking.VirtualEntityManager;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.server.PluginDisableEvent;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import java.util.logging.Logger;

/**
 * Open {@link PluginScope}s by plugin name, closed when their plugin starts disabling.
 * <p>
 * Paper fires {@link PluginDisableEvent} before the plugin's {@code onDisable} and closes the plugin's jar only
 * after it, so closing here runs the plugin's hooks and waits for its tasks while its classes still load.
 * Only names are kept, never Plugin references.
 */
public final class PluginScopes implements Listener {

    private final Map<String, PluginScope> open = new ConcurrentHashMap<>();
    private final EngineExecutor executor;
    private final VirtualEntityManager entities;
    private final ComponentRegistry components;
    private final Logger logger;
    private final Duration closeWait;
    private volatile boolean stopped;

    public PluginScopes(EngineExecutor executor, VirtualEntityManager entities, ComponentRegistry components,
                        Logger logger, Duration closeWait) {
        this.executor = Objects.requireNonNull(executor, "executor cannot be null");
        this.entities = Objects.requireNonNull(entities, "entities cannot be null");
        this.components = Objects.requireNonNull(components, "components cannot be null");
        this.logger = Objects.requireNonNull(logger, "logger cannot be null");
        this.closeWait = Objects.requireNonNull(closeWait, "closeWait cannot be null");
    }

    /**
     * The open scope of {@code owner}, created on first use.
     *
     * @throws IllegalStateException after {@link #closeAll}
     */
    public PluginScope scope(String owner) {
        Objects.requireNonNull(owner, "owner cannot be null");
        if (stopped) {
            throw new IllegalStateException("Eidos is shutting down; no new scopes");
        }
        String key = key(owner);
        PluginScope scope = open.compute(key, (ignored, existing) -> existing != null && existing.isOpen()
                ? existing
                : new PluginScope(owner, executor, entities, components, logger, closeWait, this::forget));
        if (stopped) {
            scope.close(true);
            throw new IllegalStateException("Eidos is shutting down; no new scopes");
        }
        return scope;
    }

    /** Names of plugins with an open scope. */
    public List<String> owners() {
        List<String> names = new ArrayList<>();
        for (PluginScope scope : open.values()) {
            if (scope.isOpen()) {
                names.add(scope.owner());
            }
        }
        return names;
    }

    /** Closes every scope; called when Eidos itself shuts down. Later {@link #scope} calls fail. */
    public void closeAll() {
        stopped = true;
        for (PluginScope scope : List.copyOf(open.values())) {
            scope.close(true);
        }
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onPluginDisable(PluginDisableEvent event) {
        PluginScope scope = open.get(key(event.getPlugin().getName()));
        if (scope != null) {
            scope.close();
        }
    }

    private void forget(PluginScope scope) {
        open.remove(key(scope.owner()), scope);
    }

    private static String key(String owner) {
        return owner.toLowerCase(Locale.ROOT);
    }
}
