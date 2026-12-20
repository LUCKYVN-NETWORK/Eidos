package me.stella.eidos.api;

import io.papermc.paper.plugin.configuration.PluginMeta;
import me.stella.eidos.data.registry.ComponentRegistry;
import me.stella.eidos.data.contract.ComponentLookup;
import me.stella.eidos.effects.particle.PacketParticleDispatcher;
import me.stella.eidos.effects.particle.ParticleDispatcher;
import me.stella.eidos.effects.sfx.SfxDispatcher;
import me.stella.eidos.effects.sfx.SfxLoadReport;
import me.stella.eidos.effects.sfx.dictionary.VanillaSoundDictionary;
import me.stella.eidos.effects.sfx.runtime.CompiledSfxCache;
import me.stella.eidos.effects.sfx.runtime.PacketSfxDispatcher;
import me.stella.eidos.effects.sfx.runtime.SfxRegistry;
import me.stella.eidos.effects.sound.PacketSoundDispatcher;
import me.stella.eidos.effects.sound.SoundDispatcher;
import me.stella.eidos.execution.contract.EngineExecutor;
import me.stella.eidos.execution.contract.SyncDispatcher;
import me.stella.eidos.execution.engine.BukkitSyncDispatcher;
import me.stella.eidos.execution.engine.ResilientExecutionEngine;
import me.stella.eidos.platform.bridge.ClientProtocolGate;
import me.stella.eidos.platform.bridge.PlatformBridge;
import me.stella.eidos.platform.bridge.PlatformBridgeLoader;
import me.stella.eidos.platform.bridge.PlatformVersion;
import me.stella.eidos.platform.lifecycle.BukkitLifecycleBridge;
import me.stella.eidos.platform.lifecycle.PluginScopes;
import me.stella.eidos.platform.lifecycle.ReloadGuard;
import me.stella.eidos.platform.lifecycle.TickEndDrainTrigger;
import me.stella.eidos.platform.network.ConnectionTrafficShaper;
import me.stella.eidos.platform.network.PacketFrame;
import me.stella.eidos.platform.network.PacketFrameCoordinator;
import me.stella.eidos.platform.network.SwiftNetworkProfile;
import me.stella.eidos.platform.network.ViewerBackpressure;
import me.stella.eidos.platform.spatial.PlayerLocator;
import me.stella.eidos.platform.spatial.PlayerSpatialIndex;
import me.stella.eidos.runtime.tracking.VirtualEntityManager;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.event.HandlerList;
import org.bukkit.plugin.Plugin;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.Nullable;

import java.nio.file.Path;
import java.time.Duration;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * The Eidos runtime: owns the execution engine, entity manager, dispatchers and player index, and implements
 * {@link EidosService}. The Eidos plugin builds and starts one; a plugin that shades Eidos builds its own.
 * <p>
 * Plugins that consume Eidos only use {@link EidosService}. The members that are not part of that interface
 * ({@link #start}, {@link #shutdown}, {@link #close}, the builder and the engine accessors) are for the plugin that
 * hosts the runtime.
 * <p>
 * Lifecycle: call {@link #start()} once in {@code onEnable} and {@link #close()} (or {@link #shutdown()}) in
 * {@code onDisable}. Bukkit cancels a plugin's tasks at disable, so queued main-thread hops and pending
 * {@code SYNC} statuses settle with {@code RejectedExecutionException} only through that call; a status failed
 * that way means its task never ran.
 */
public final class EidosRuntime implements EidosService, AutoCloseable {

    private final @Nullable Plugin ownerPlugin;
    private final Logger logger;
    private final PlatformVersion platformVersion;
    private final PlatformBridge bridge;
    private final ResilientExecutionEngine executor;
    private final ClientProtocolGate protocolGate;
    private final PlayerSpatialIndex spatialIndex;
    private final PacketFrameCoordinator frameCoordinator;
    private final VirtualEntityManager entityManager;
    private final PacketSoundDispatcher soundDispatcher;
    private final SfxRegistry sfxRegistry;
    private final PacketSfxDispatcher sfxDispatcher;
    private final PacketParticleDispatcher particleDispatcher;
    private final ComponentRegistry componentRegistry;
    private final BukkitLifecycleBridge lifecycleBridge;
    private final SwiftNetworkProfile swiftProfile;
    private final ConnectionTrafficShaper trafficShaper;
    private final PluginScopes scopes;
    private final @Nullable ReloadGuard reloadGuard;
    private final @Nullable TickEndDrainTrigger tickEndDrainTrigger;
    private final EidosConfig config;

    /** How long closing a plugin's scope waits for that plugin's running Eidos tasks. */
    private static final Duration SCOPE_CLOSE_WAIT = Duration.ofSeconds(2);

    private volatile boolean started;
    private volatile boolean stopped;

    private EidosRuntime(@Nullable Plugin ownerPlugin,
                         Logger logger,
                         PlatformVersion platformVersion,
                         PlatformBridge bridge,
                         SyncDispatcher syncDispatcher,
                         EidosConfig config,
                         @Nullable Path sfxDirectory,
                         @Nullable Path sfxCacheDirectory,
                         boolean registerBukkitLifecycle) {
        this.config = Objects.requireNonNull(config, "config cannot be null");
        this.ownerPlugin = ownerPlugin;
        this.logger = Objects.requireNonNull(logger, "logger cannot be null");
        this.platformVersion = Objects.requireNonNull(platformVersion, "platformVersion cannot be null");
        this.bridge = Objects.requireNonNull(bridge, "bridge cannot be null");
        this.executor = new ResilientExecutionEngine(logger, syncDispatcher, config.asyncThreads());
        this.protocolGate = new ClientProtocolGate();
        this.swiftProfile = SwiftNetworkProfile.detect();
        this.trafficShaper = new ConnectionTrafficShaper(bridge, config.trafficShaper(), swiftProfile);
        this.spatialIndex = new PlayerSpatialIndex(bridge, executor, logger, config.spatialSnapshotPeriodMillis());
        this.frameCoordinator = new PacketFrameCoordinator(bridge, executor, spatialIndex, trafficShaper, logger);
        this.entityManager = new VirtualEntityManager(
                bridge, executor, spatialIndex, frameCoordinator, protocolGate,
                config.clientViewLimit(), config.defaultEntityExecutionMode()
        );
        this.spatialIndex.setMovementListener(entityManager::markBudgetsDirty);
        this.spatialIndex.setSnapshotListener(entityManager::onSnapshotPublished);
        this.soundDispatcher = new PacketSoundDispatcher(
                bridge, spatialIndex, executor, trafficShaper, logger,
                config.defaultEffectExecutionMode(), config.maxSoundsPerTick()
        );
        this.sfxRegistry = new SfxRegistry();
        VanillaSoundDictionary soundDictionary = new VanillaSoundDictionary(
                bridge.soundAssets(), sfxCacheDirectory, config.sfx(), executor,
                System::currentTimeMillis, logger, platformVersion.versionString());
        Path compiledCacheDir = sfxCacheDirectory != null ? sfxCacheDirectory.resolve("compiled") : null;
        CompiledSfxCache compiledCache = new CompiledSfxCache(
                compiledCacheDir,
                config.sfx().cacheEnabled(),
                config.sfx().cacheMaxEntries(),
                config.sfx().cacheMaxBytes(),
                logger
        );
        this.sfxDispatcher = new PacketSfxDispatcher(
                bridge, spatialIndex, executor, trafficShaper, logger,
                sfxRegistry, config.sfx(), sfxDirectory, soundDictionary, compiledCache,
                System::currentTimeMillis, false
        );
        this.particleDispatcher = new PacketParticleDispatcher(
                bridge, spatialIndex, executor, frameCoordinator, trafficShaper,
                config.defaultEffectExecutionMode()
        );
        this.componentRegistry = new ComponentRegistry();
        this.scopes = new PluginScopes(executor, entityManager, componentRegistry,
                sfxRegistry, sfxDispatcher, logger, SCOPE_CLOSE_WAIT);
        this.reloadGuard = ownerPlugin != null && registerBukkitLifecycle && config.reloadGuardEnabled()
                ? new ReloadGuard(ownerPlugin.getName(), this::dependents, logger)
                : null;
        this.lifecycleBridge = registerBukkitLifecycle
                ? new BukkitLifecycleBridge(spatialIndex, protocolGate, frameCoordinator, trafficShaper,
                entityManager, soundDispatcher, sfxDispatcher)
                : null;
        this.tickEndDrainTrigger = registerBukkitLifecycle
                ? new TickEndDrainTrigger(entityManager, sfxDispatcher)
                : null;
    }

    /**
     * Starts a builder for a runtime hosted by {@code plugin}: it binds the bridge for the running server version
     * and registers Bukkit listeners on {@link #start()}.
     *
     * @param plugin the hosting plugin, not null
     * @return a new builder
     */
    public static Builder builder(Plugin plugin) {
        Objects.requireNonNull(plugin, "plugin cannot be null");
        return new Builder(plugin);
    }

    /**
     * Starts a builder for a runtime without a hosting plugin, for tests and embedding: no Bukkit listeners are
     * registered and main-thread work goes to {@code syncDispatcher}.
     *
     * @param logger         where the runtime logs, not null
     * @param syncDispatcher main-thread dispatch, not null
     * @param bridge         the packet bridge, not null
     * @return a new builder
     */
    public static Builder builder(Logger logger, SyncDispatcher syncDispatcher, PlatformBridge bridge) {
        return new Builder(logger, syncDispatcher, bridge);
    }

    /**
     * Starts the runtime: begins player snapshots, loads the tracking ranges, registers the Bukkit listeners and
     * seeds the players already online. Does nothing when already started or shut down.
     * <p>
     * Threading: main thread, from {@code onEnable}.
     */
    public synchronized void start() {
        if (started || stopped) {
            return;
        }
        started = true;
        if (config.vanillaRenderRange()) {
            if (lifecycleBridge != null && ownerPlugin != null) {
                lifecycleBridge.loadTrackingRanges();
            }
            entityManager.useVanillaRenderRange();
        } else {
            entityManager.setRenderRange(config.renderRange());
        }
        spatialIndex.start();
        if (ownerPlugin != null && lifecycleBridge != null) {
            Bukkit.getPluginManager().registerEvents(lifecycleBridge, ownerPlugin);
            Bukkit.getPluginManager().registerEvents(scopes, ownerPlugin);
            registerTickEndDrains();
            if (reloadGuard != null) {
                Bukkit.getPluginManager().registerEvents(reloadGuard, ownerPlugin);
            }
            for (Player online : Bukkit.getOnlinePlayers()) {
                spatialIndex.seedPlayer(online);
                spatialIndex.seedSentChunks(online);
                protocolGate.observe(online);
            }
        }
        sfxDispatcher.start();
        sfxDispatcher.reload().exceptionally(ex -> {
            logger.log(Level.WARNING, "[Eidos] Initial SFX directory scan failed.", ex);
            return SfxLoadReport.empty();
        });
        logger.info("[Eidos] Runtime started (mc=" + platformVersion.versionString()
                + ", bridge=" + bridge.targetVersion()
                + ", " + swiftProfile.describe() + ").");
    }

    /**
     * Shuts the runtime down: closes every plugin scope (their hooks and tasks still run against a live
     * runtime), marks the executor as shutting down, stops the dispatchers, despawns every virtual entity for its
     * viewers, and closes the engine. Idempotent. Afterwards the dispatchers do nothing and
     * {@link #scope(Plugin)} throws.
     * <p>
     * Threading: main thread, from {@code onDisable}; blocks while scope tasks finish (bounded).
     */
    public synchronized void shutdown() {
        if (stopped) {
            return;
        }
        stopped = true;
        started = false;
        // Consumers' hooks and tasks still run against a live runtime before it stops.
        scopes.closeAll();
        executor.markShuttingDown();
        entityManager.disableTickAlignedDrains();
        sfxDispatcher.disableTickAlignedDrains();
        soundDispatcher.shutdown();
        sfxDispatcher.shutdown();
        particleDispatcher.shutdown();
        entityManager.despawnAll();
        spatialIndex.shutdown();
        frameCoordinator.clearAllPipelines();
        trafficShaper.clear();
        protocolGate.clear();
        if (lifecycleBridge != null) {
            HandlerList.unregisterAll(lifecycleBridge);
            HandlerList.unregisterAll(scopes);
            if (tickEndDrainTrigger != null) {
                HandlerList.unregisterAll(tickEndDrainTrigger);
            }
            if (reloadGuard != null) {
                HandlerList.unregisterAll(reloadGuard);
            }
        }
        bridge.shutdown();
        executor.close();
    }

    /** Main-thread entity changes wait for the end of the tick; stays off if the server has no tick-end event. */
    private void registerTickEndDrains() {
        if (tickEndDrainTrigger == null) {
            return;
        }
        try {
            Bukkit.getPluginManager().registerEvents(tickEndDrainTrigger, ownerPlugin);
            entityManager.enableTickAlignedDrains();
            sfxDispatcher.enableTickAlignedDrains();
        } catch (LinkageError | RuntimeException e) {
            logger.log(Level.WARNING, "[Eidos] Tick-end event unavailable; entity drains start as soon as requested.", e);
        }
    }

    /** Same as {@link #shutdown()}. */
    @Override
    public void close() {
        shutdown();
    }

    /** The shared engine, for the bootstrap and tests. Plugins use {@code scope(plugin).executor()}. */
    @ApiStatus.Internal
    public EngineExecutor engine() {
        return executor;
    }

    /** The entity manager, for the engine, hosts and tests; consumers create entities through their scope. */
    @ApiStatus.Internal
    public VirtualEntityManager entityManager() {
        return entityManager;
    }

    @Override
    public void setGlobalViewerBlacklisted(UUID viewer, boolean blacklisted) {
        entityManager.setGlobalViewerBlacklisted(viewer, blacklisted);
    }

    @Override
    public boolean isGlobalViewerBlacklisted(UUID viewer) {
        return entityManager.isGlobalViewerBlacklisted(viewer);
    }

    @Override
    public int activeEntityCount() {
        return entityManager.activeCount();
    }

    @Override
    public SoundDispatcher sounds() {
        return soundDispatcher;
    }

    @Override
    public SfxDispatcher sfx() {
        return sfxDispatcher;
    }

    /** The SFX registry, for engine diagnostics and tests; engine-only. */
    @ApiStatus.Internal
    public SfxRegistry sfxRegistry() {
        return sfxRegistry;
    }

    /** The lazy per-version vanilla SFX dictionary, for engine diagnostics and tests; engine-only. */
    @ApiStatus.Internal
    public @Nullable VanillaSoundDictionary sfxDictionary() {
        return sfxDispatcher.dictionary();
    }

    @Override
    public ParticleDispatcher particles() {
        return particleDispatcher;
    }

    @Override
    public PlayerLocator players() {
        return spatialIndex;
    }

    @Override
    public PacketFrame openPacketFrame() {
        return frameCoordinator.openFrame();
    }

    @Override
    public ComponentLookup components() {
        return componentRegistry;
    }

    @Override
    public EidosScope scope(Plugin owner) {
        return scopes.scope(owner);
    }

    /** The scope named {@code owner}, for hosts and tests that have no Plugin instance. */
    @ApiStatus.Internal
    public EidosScope scope(String owner) {
        return scopes.scope(owner);
    }

    /**
     * Names of enabled plugins that would keep stale Eidos classes if Eidos were reloaded under them: those
     * declaring Eidos as a dependency or soft dependency, and those holding an open {@link EidosScope}.
     */
    public List<String> dependents() {
        Set<String> names = new LinkedHashSet<>();
        if (ownerPlugin != null) {
            String self = ownerPlugin.getName();
            for (Plugin plugin : Bukkit.getPluginManager().getPlugins()) {
                if (plugin == ownerPlugin || !plugin.isEnabled()) {
                    continue;
                }
                PluginMeta meta = plugin.getPluginMeta();
                if (containsIgnoreCase(meta.getPluginDependencies(), self)
                        || containsIgnoreCase(meta.getPluginSoftDependencies(), self)) {
                    names.add(plugin.getName());
                }
            }
        }
        names.addAll(scopes.owners());
        return List.copyOf(names);
    }

    private static boolean containsIgnoreCase(Collection<String> names, String name) {
        for (String candidate : names) {
            if (candidate.equalsIgnoreCase(name)) {
                return true;
            }
        }
        return false;
    }

    /** Names of plugins holding an open {@link EidosScope}. */
    public List<String> scopeOwners() {
        return scopes.owners();
    }

    @Override
    public PlatformVersion platformVersion() {
        return platformVersion;
    }

    @Override
    public boolean isRunning() {
        return started && !stopped && !executor.isClosed();
    }

    /** The frame coordinator, for hosts and tests; plugins use {@link #openPacketFrame()}. */
    @ApiStatus.Internal
    public PacketFrameCoordinator frameCoordinator() {
        return frameCoordinator;
    }

    /** The per-viewer traffic shaper, for hosts and tests; engine-only. */
    @ApiStatus.Internal
    public ConnectionTrafficShaper trafficShaper() {
        return trafficShaper;
    }

    /** The detected network profile, for hosts and tests; engine-only. */
    @ApiStatus.Internal
    public SwiftNetworkProfile swiftProfile() {
        return swiftProfile;
    }

    /** The per-viewer congestion tracker, for hosts and tests; engine-only. */
    @ApiStatus.Internal
    public ViewerBackpressure backpressure() {
        return trafficShaper.backpressure();
    }

    @Override
    public PlatformBridge bridge() {
        return bridge;
    }

    /** Builder for {@link EidosRuntime}. */
    public static final class Builder {
        private final @Nullable Plugin plugin;
        private final Logger logger;
        private @Nullable SyncDispatcher syncDispatcher;
        private @Nullable PlatformBridge bridge;
        private @Nullable PlatformVersion platformVersion;
        private EidosConfig config = EidosConfig.defaults();
        private @Nullable Path sfxDirectory;
        private @Nullable Path sfxCacheDirectory;
        private boolean registerBukkitLifecycle;

        private Builder(Plugin plugin) {
            this.plugin = plugin;
            this.logger = plugin.getLogger();
            this.syncDispatcher = new BukkitSyncDispatcher(plugin);
            this.platformVersion = PlatformVersion.parse(plugin.getServer().getBukkitVersion());
            this.registerBukkitLifecycle = true;
        }

        private Builder(Logger logger, SyncDispatcher syncDispatcher, PlatformBridge bridge) {
            this.plugin = null;
            this.logger = Objects.requireNonNull(logger, "logger cannot be null");
            this.syncDispatcher = Objects.requireNonNull(syncDispatcher, "syncDispatcher cannot be null");
            this.bridge = Objects.requireNonNull(bridge, "bridge cannot be null");
            this.platformVersion = PlatformVersion.parse(bridge.targetVersion());
            this.registerBukkitLifecycle = false;
        }

        /** Sets the configuration; the default is {@link EidosConfig#defaults()}. Not null. */
        public Builder config(EidosConfig config) {
            this.config = Objects.requireNonNull(config, "config cannot be null");
            return this;
        }

        /** Uses {@code bridge} instead of binding one for the server version. Not null. */
        public Builder platformBridge(PlatformBridge bridge) {
            this.bridge = Objects.requireNonNull(bridge, "bridge cannot be null");
            return this;
        }

        /** Overrides the detected server version. Not null. */
        public Builder platformVersion(PlatformVersion version) {
            this.platformVersion = Objects.requireNonNull(version, "version cannot be null");
            return this;
        }

        /** Overrides the main-thread dispatcher. Not null. */
        public Builder syncDispatcher(SyncDispatcher syncDispatcher) {
            this.syncDispatcher = Objects.requireNonNull(syncDispatcher, "syncDispatcher cannot be null");
            return this;
        }

        /** Overrides the shared SFX folder scanned at startup and reload, or {@code null} to disable scanning. */
        public Builder sfxDirectory(@Nullable Path sfxDirectory) {
            this.sfxDirectory = sfxDirectory;
            return this;
        }

        /** Overrides the disk cache folder for extracted or fetched vanilla SFX wave banks. */
        public Builder sfxCacheDirectory(@Nullable Path sfxCacheDirectory) {
            this.sfxCacheDirectory = sfxCacheDirectory;
            return this;
        }

        /**
         * Builds the runtime without starting it.
         *
         * @return a new, not yet started runtime
         * @throws IllegalStateException if no bridge was given and there is no hosting plugin to bind one
         */
        public EidosRuntime build() {
            PlatformBridge resolvedBridge = this.bridge;
            if (resolvedBridge == null) {
                if (plugin == null) {
                    throw new IllegalStateException("PlatformBridge must be provided when building without a Plugin");
                }
                resolvedBridge = PlatformBridgeLoader.bind(
                        plugin.getServer(),
                        plugin.getClass().getClassLoader(),
                        logger
                );
            }
            Path resolvedSfxDir = this.sfxDirectory != null
                    ? this.sfxDirectory
                    : (plugin != null ? plugin.getDataFolder().toPath().resolve(config.sfx().directory()) : null);
            Path resolvedCacheDir = this.sfxCacheDirectory != null
                    ? this.sfxCacheDirectory
                    : (plugin != null ? plugin.getDataFolder().toPath().resolve(config.sfx().directory()).resolve("cache") : null);
            return new EidosRuntime(
                    plugin,
                    logger,
                    platformVersion,
                    resolvedBridge,
                    syncDispatcher,
                    config,
                    resolvedSfxDir,
                    resolvedCacheDir,
                    registerBukkitLifecycle
            );
        }
    }
}
