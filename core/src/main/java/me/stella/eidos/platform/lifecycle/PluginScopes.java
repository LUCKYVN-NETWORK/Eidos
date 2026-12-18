package me.stella.eidos.platform.lifecycle;

import me.stella.eidos.data.registry.ComponentRegistry;
import me.stella.eidos.effects.sfx.runtime.PacketSfxDispatcher;
import me.stella.eidos.effects.sfx.runtime.SfxRegistry;
import me.stella.eidos.execution.contract.EngineExecutor;
import me.stella.eidos.runtime.tracking.VirtualEntityManager;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.server.PluginDisableEvent;
import org.bukkit.plugin.Plugin;
import org.jetbrains.annotations.Nullable;

import java.lang.ref.WeakReference;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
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
 * Scopes are keyed by name; Plugin instances are held only weakly, to refuse a disabled instance a new scope.
 */
public final class PluginScopes implements Listener {

    private final Map<String, PluginScope> open = new ConcurrentHashMap<>();
    private final EngineExecutor executor;
    private final VirtualEntityManager entities;
    private final ComponentRegistry components;
    private final @Nullable SfxRegistry sfxRegistry;
    private final @Nullable PacketSfxDispatcher sfxDispatcher;
    private final Logger logger;
    private final Duration closeWait;
    private volatile boolean stopped;
    /**
     * The last disabled instance of each plugin, by lower-cased name, held weakly and compared by identity:
     * Bukkit's {@code PluginBase} defines equals and hashCode by name, so an equality-based set would also
     * refuse the new instance a plugman reload creates. One entry per plugin name.
     */
    private final Map<String, WeakReference<Plugin>> disabled = new HashMap<>();

    public PluginScopes(EngineExecutor executor, VirtualEntityManager entities, ComponentRegistry components,
                        Logger logger, Duration closeWait) {
        this(executor, entities, components, null, null, logger, closeWait);
    }

    public PluginScopes(EngineExecutor executor,
                        VirtualEntityManager entities,
                        ComponentRegistry components,
                        @Nullable SfxRegistry sfxRegistry,
                        @Nullable PacketSfxDispatcher sfxDispatcher,
                        Logger logger,
                        Duration closeWait) {
        this.executor = Objects.requireNonNull(executor, "executor cannot be null");
        this.entities = Objects.requireNonNull(entities, "entities cannot be null");
        this.components = Objects.requireNonNull(components, "components cannot be null");
        this.sfxRegistry = sfxRegistry;
        this.sfxDispatcher = sfxDispatcher;
        this.logger = Objects.requireNonNull(logger, "logger cannot be null");
        this.closeWait = Objects.requireNonNull(closeWait, "closeWait cannot be null");
    }

    /**
     * The open scope of {@code plugin}, created on first use.
     *
     * @throws IllegalStateException after {@link #closeAll}, or when this very plugin instance was disabled
     *                               (its scope was closed for that): a disabled plugin cannot own anything
     *                               new, and a reloaded instance is a different object with a fresh scope
     */
    public PluginScope scope(Plugin plugin) {
        Objects.requireNonNull(plugin, "plugin cannot be null");
        if (wasDisabled(plugin)) {
            throw disabledException(plugin);
        }
        PluginScope scope = scope(plugin.getName());
        if (wasDisabled(plugin)) {
            scope.close(true);
            throw disabledException(plugin);
        }
        return scope;
    }

    private static IllegalStateException disabledException(Plugin plugin) {
        return new IllegalStateException("Plugin '" + plugin.getName() + "' is disabled; its Eidos scope was closed. "
                + "Do not call scope() from onDisable: keep the scope from onEnable and release resources in "
                + "scope.onClose(...) hooks.");
    }

    /**
     * The open scope named {@code owner}, created on first use. A scope of that name that is still closing is
     * waited for first (bounded), so the new scope never overlaps its predecessor's teardown.
     *
     * @throws IllegalStateException after {@link #closeAll}
     */
    public PluginScope scope(String owner) {
        Objects.requireNonNull(owner, "owner cannot be null");
        if (stopped) {
            throw new IllegalStateException("Eidos is shutting down; no new scopes");
        }
        String key = key(owner);
        PluginScope closing = open.get(key);
        if (closing != null && closing.isClosing()) {
            // Outside compute(): the closing scope removes itself from the map when it finishes.
            closing.awaitClosed();
        }
        PluginScope scope = open.compute(key, (ignored, existing) -> existing != null && existing.isOpen()
                ? existing
                : new PluginScope(owner, executor, entities, components, sfxRegistry, sfxDispatcher,
                logger, closeWait, this::forget));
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
                names.add(scope.id().name());
            }
        }
        return names;
    }

    private boolean wasDisabled(Plugin plugin) {
        synchronized (disabled) {
            WeakReference<Plugin> last = disabled.get(key(plugin.getName()));
            return last != null && last.get() == plugin;
        }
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
        pluginDisabled(event.getPlugin());
    }

    void pluginDisabled(Plugin plugin) {
        // Recorded before the close, so a scope() call racing it cannot slip a new scope in behind the close.
        synchronized (disabled) {
            disabled.put(key(plugin.getName()), new WeakReference<>(plugin));
        }
        PluginScope scope = open.get(key(plugin.getName()));
        if (scope != null) {
            scope.close();
        }
    }

    private void forget(PluginScope scope) {
        open.remove(key(scope.id().name()), scope);
    }

    private static String key(String owner) {
        return owner.toLowerCase(Locale.ROOT);
    }
}
