package me.stella.eidos.effects.sfx.runtime;

import me.stella.eidos.api.ScopeId;
import me.stella.eidos.effects.sfx.SfxConfig;
import me.stella.eidos.effects.sfx.SfxDispatcher;
import me.stella.eidos.effects.sfx.SfxId;
import me.stella.eidos.effects.sfx.SfxInfo;
import me.stella.eidos.effects.sfx.SfxLoadReport;
import me.stella.eidos.effects.sfx.SfxRequest;
import me.stella.eidos.effects.sfx.codec.AudioFileDecoder;
import me.stella.eidos.effects.sfx.codec.PcmAudio;
import me.stella.eidos.effects.sfx.dictionary.ClientSoundMirror;
import me.stella.eidos.effects.sfx.dictionary.DictionarySfxCompiler;
import me.stella.eidos.effects.sfx.dictionary.EsdxIndex;
import me.stella.eidos.effects.sfx.dictionary.VanillaSoundDictionary;
import me.stella.eidos.effects.sfx.dsp.CompiledSfx;
import me.stella.eidos.effects.sfx.dsp.FourierSfxCompiler;
import me.stella.eidos.effects.sfx.dsp.SfxInstrument;
import me.stella.eidos.effects.sfx.dsp.SfxInstrumentPalette;
import me.stella.eidos.effects.sound.SoundPriority;
import me.stella.eidos.execution.contract.EngineExecutor;
import me.stella.eidos.execution.contract.ExecutionMode;
import me.stella.eidos.execution.contract.TaskHandle;
import me.stella.eidos.execution.primitive.AtomicSlot;
import me.stella.eidos.platform.bridge.PlatformBridge;
import me.stella.eidos.platform.network.ConnectionTrafficShaper;
import me.stella.eidos.platform.network.PacketPriority;
import me.stella.eidos.platform.network.ViewerBackpressure;
import me.stella.eidos.platform.spatial.PlayerSnapshot;
import me.stella.eidos.platform.spatial.PlayerSpatialIndex;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.Nullable;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.PriorityQueue;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.Semaphore;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.LongAdder;
import java.util.function.BooleanSupplier;
import java.util.function.LongSupplier;
import java.util.logging.Level;
import java.util.logging.Logger;
import java.util.stream.Stream;

/**
 * Engine-only runtime dispatcher for Fourier-compiled SFX sequences.
 * <p>
 * Compilation runs on {@link ExecutionMode#VIRTUAL} under a bounded CPU semaphore, while
 * playback advances on a central single-flight monotonic 50 ms cursor delivering at most one coalesced packet
 * bundle per viewer per tick across all simultaneous playbacks.
 */
@ApiStatus.Internal
public final class PacketSfxDispatcher implements SfxDispatcher {

    private enum PlaybackMode {
        AREA,
        TARGETED_FIXED,
        TARGETED_FOLLOW
    }

    private static final class ActivePlayback {
        private final long playbackId;
        private final ScopeId owner;
        private final CompiledSfx compiled;
        private final SfxRequest request;
        private final PlaybackMode mode;
        private final @Nullable UUID worldId;
        private final double x;
        private final double y;
        private final double z;
        private final double range;
        private final @Nullable Set<UUID> targetPlayers;
        private final long startedAtMillis;
        private int nextTick;
        private @Nullable Map<Long, Optional<DictionarySfxCompiler.RevoicedHit>> revoiceCache;

        private ActivePlayback(long playbackId,
                               ScopeId owner,
                               CompiledSfx compiled,
                               SfxRequest request,
                               PlaybackMode mode,
                               @Nullable UUID worldId,
                               double x,
                               double y,
                               double z,
                               double range,
                               @Nullable Set<UUID> targetPlayers,
                               long startedAtMillis) {
            this.playbackId = playbackId;
            this.owner = owner;
            this.compiled = compiled;
            this.request = request;
            this.mode = mode;
            this.worldId = worldId;
            this.x = x;
            this.y = y;
            this.z = z;
            this.range = range;
            this.targetPlayers = targetPlayers;
            this.startedAtMillis = startedAtMillis;
        }

        private static ActivePlayback area(long id,
                                           ScopeId owner,
                                           CompiledSfx compiled,
                                           SfxRequest request,
                                           UUID worldId,
                                           double x,
                                           double y,
                                           double z,
                                           double range,
                                           long startedAtMillis) {
            return new ActivePlayback(id, owner, compiled, request, PlaybackMode.AREA,
                    worldId, x, y, z, range, null, startedAtMillis);
        }

        private static ActivePlayback targetedFixed(long id,
                                                    ScopeId owner,
                                                    CompiledSfx compiled,
                                                    SfxRequest request,
                                                    UUID worldId,
                                                    double x,
                                                    double y,
                                                    double z,
                                                    Set<UUID> targets,
                                                    long startedAtMillis) {
            return new ActivePlayback(id, owner, compiled, request, PlaybackMode.TARGETED_FIXED,
                    worldId, x, y, z, 0.0d, targets, startedAtMillis);
        }

        private static ActivePlayback targetedFollow(long id,
                                                     ScopeId owner,
                                                     CompiledSfx compiled,
                                                     SfxRequest request,
                                                     Set<UUID> targets,
                                                     long startedAtMillis) {
            return new ActivePlayback(id, owner, compiled, request, PlaybackMode.TARGETED_FOLLOW,
                    null, 0.0d, 0.0d, 0.0d, 0.0d, targets, startedAtMillis);
        }
    }

    private record VoiceSpec(
            String soundKey,
            float pitch,
            float volume,
            long seed,
            int sourceDurationMillis,
            double audibleRadius
    ) {
    }

    private record CandidateVoice(
            long playbackId,
            int tick,
            int voiceIndex,
            Object packet,
            SoundPriority requestPriority,
            int salience,
            int sourceDurationMillis
    ) {
    }

    private record CoalescedEntry(List<Object> chunks, int estimatedBytes) {
    }

    private record ScanCandidate(SfxId id, String relativePath, Path file, long lastModifiedMillis, long fileSize) {
    }

    private record FileStamp(long size, long lastModifiedMillis) {
    }

    private record CompileOutcome(
            SfxId id,
            String relativePath,
            @Nullable CompiledSfx compiled,
            @Nullable String failureMessage,
            boolean cancelled
    ) {
    }

    private static final class LiveVoiceTracker {
        private final PriorityQueue<Long> expirations = new PriorityQueue<>();

        private void pruneExpired(long nowMillis) {
            while (!expirations.isEmpty() && expirations.peek() <= nowMillis) {
                expirations.poll();
            }
        }

        private int size() {
            return expirations.size();
        }

        private void record(long expiresAtMillis) {
            expirations.add(expiresAtMillis);
        }
    }

    private final PlatformBridge bridge;
    private final PlayerSpatialIndex spatialIndex;
    private final EngineExecutor executor;
    private final ConnectionTrafficShaper trafficShaper;
    private final Logger logger;
    private final SfxRegistry registry;
    private final SfxConfig config;
    private final @Nullable Path sharedDirectory;
    private final @Nullable VanillaSoundDictionary dictionary;
    private final @Nullable CompiledSfxCache compiledCache;
    private final List<Path> excludedScanDirs;
    private final LongSupplier clockMillis;
    private final Semaphore compilationGate;

    private final ConcurrentHashMap<Long, ActivePlayback> activePlaybacks = new ConcurrentHashMap<>();
    private final AtomicLong nextPlaybackId = new AtomicLong(1L);
    private final ConcurrentHashMap<UUID, LiveVoiceTracker> liveVoices = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<SfxId, CompletableFuture<CompileOutcome>> inFlightDynamic = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<SfxId, FileStamp> failedDynamicStamps = new ConcurrentHashMap<>();
    private final AtomicBoolean drainScheduled = new AtomicBoolean(false);
    private final AtomicBoolean dynamicPollInFlight = new AtomicBoolean(false);
    private final AtomicBoolean started = new AtomicBoolean(false);
    private final AtomicSlot<TaskHandle<?>> fallbackTask = AtomicSlot.empty();
    private final AtomicSlot<TaskHandle<?>> dynamicPollTask = AtomicSlot.empty();
    private final Object tickLock = new Object();
    private final Object liveVoicesLock = new Object();

    private final LongAdder dispatchedFrames = new LongAdder();
    private final LongAdder dispatchedPackets = new LongAdder();
    private final LongAdder droppedPlaybacks = new LongAdder();

    private volatile long lastIdleCheckMillis;
    private volatile boolean tickAligned;
    private volatile boolean running = true;

    public PacketSfxDispatcher(PlatformBridge bridge,
                               PlayerSpatialIndex spatialIndex,
                               EngineExecutor executor,
                               ConnectionTrafficShaper trafficShaper,
                               Logger logger,
                               SfxRegistry registry,
                               SfxConfig config,
                               @Nullable Path sharedDirectory) {
        this(bridge, spatialIndex, executor, trafficShaper, logger, registry, config, sharedDirectory,
                (VanillaSoundDictionary) null, System::currentTimeMillis, false);
    }

    public PacketSfxDispatcher(PlatformBridge bridge,
                               PlayerSpatialIndex spatialIndex,
                               EngineExecutor executor,
                               ConnectionTrafficShaper trafficShaper,
                               Logger logger,
                               SfxRegistry registry,
                               SfxConfig config,
                               @Nullable Path sharedDirectory,
                               LongSupplier clockMillis,
                               boolean startScheduler) {
        this(bridge, spatialIndex, executor, trafficShaper, logger, registry, config, sharedDirectory,
                (VanillaSoundDictionary) null, clockMillis, startScheduler);
    }

    public PacketSfxDispatcher(PlatformBridge bridge,
                               PlayerSpatialIndex spatialIndex,
                               EngineExecutor executor,
                               ConnectionTrafficShaper trafficShaper,
                               Logger logger,
                               SfxRegistry registry,
                               SfxConfig config,
                               @Nullable Path sharedDirectory,
                               @Nullable Path dictionaryCacheDir,
                               LongSupplier clockMillis,
                               boolean startScheduler) {
        this(bridge, spatialIndex, executor, trafficShaper, logger, registry, config, sharedDirectory,
                new VanillaSoundDictionary(bridge.soundAssets(), dictionaryCacheDir, config, executor, clockMillis, logger),
                clockMillis, startScheduler);
    }

    public PacketSfxDispatcher(PlatformBridge bridge,
                               PlayerSpatialIndex spatialIndex,
                               EngineExecutor executor,
                               ConnectionTrafficShaper trafficShaper,
                               Logger logger,
                               SfxRegistry registry,
                               SfxConfig config,
                               @Nullable Path sharedDirectory,
                               @Nullable VanillaSoundDictionary dictionary,
                               LongSupplier clockMillis,
                               boolean startScheduler) {
        this(bridge, spatialIndex, executor, trafficShaper, logger, registry, config, sharedDirectory,
                dictionary, defaultCompiledCache(sharedDirectory, config, logger), clockMillis, startScheduler);
    }

    public PacketSfxDispatcher(PlatformBridge bridge,
                               PlayerSpatialIndex spatialIndex,
                               EngineExecutor executor,
                               ConnectionTrafficShaper trafficShaper,
                               Logger logger,
                               SfxRegistry registry,
                               SfxConfig config,
                               @Nullable Path sharedDirectory,
                               @Nullable VanillaSoundDictionary dictionary,
                               @Nullable CompiledSfxCache compiledCache,
                               LongSupplier clockMillis,
                               boolean startScheduler) {
        this.bridge = Objects.requireNonNull(bridge, "bridge cannot be null");
        this.spatialIndex = Objects.requireNonNull(spatialIndex, "spatialIndex cannot be null");
        this.executor = Objects.requireNonNull(executor, "executor cannot be null");
        this.trafficShaper = Objects.requireNonNull(trafficShaper, "trafficShaper cannot be null");
        this.logger = Objects.requireNonNull(logger, "logger cannot be null");
        this.registry = Objects.requireNonNull(registry, "registry cannot be null");
        this.config = Objects.requireNonNull(config, "config cannot be null");
        this.sharedDirectory = sharedDirectory;
        this.dictionary = dictionary;
        this.compiledCache = compiledCache;
        this.excludedScanDirs = buildExcludedDirs(dictionary, compiledCache);
        this.clockMillis = Objects.requireNonNull(clockMillis, "clockMillis cannot be null");
        this.lastIdleCheckMillis = this.clockMillis.getAsLong();
        this.compilationGate = new Semaphore(this.config.maxConcurrentCompilations());
        if (startScheduler) {
            start();
        }
    }

    private static @Nullable CompiledSfxCache defaultCompiledCache(@Nullable Path sharedDirectory,
                                                                   SfxConfig config,
                                                                   Logger logger) {
        if (sharedDirectory == null || !config.cacheEnabled()) {
            return null;
        }
        return new CompiledSfxCache(
                sharedDirectory.resolve("cache").resolve("compiled"),
                true,
                config.cacheMaxEntries(),
                config.cacheMaxBytes(),
                logger
        );
    }

    private static List<Path> buildExcludedDirs(@Nullable VanillaSoundDictionary dictionary,
                                                @Nullable CompiledSfxCache compiledCache) {
        List<Path> excluded = new ArrayList<>(2);
        if (compiledCache != null && compiledCache.cacheDirectory() != null) {
            Path dir = compiledCache.cacheDirectory().toAbsolutePath().normalize();
            excluded.add(dir);
            Path parent = dir.getParent();
            if (parent != null && "cache".equals(parent.getFileName() != null ? parent.getFileName().toString() : "")) {
                excluded.add(parent);
            }
        }
        if (dictionary != null && dictionary.bankStore() != null && dictionary.bankStore().bankPath() != null) {
            Path bankParent = dictionary.bankStore().bankPath().getParent();
            if (bankParent != null) {
                Path norm = bankParent.toAbsolutePath().normalize();
                if (!excluded.contains(norm)) {
                    excluded.add(norm);
                }
            }
        }
        return List.copyOf(excluded);
    }

    /** Engine-only accessor for the active version's lazy vanilla SFX dictionary. */
    @ApiStatus.Internal
    public @Nullable VanillaSoundDictionary dictionary() {
        return dictionary;
    }

    /** Engine-only accessor for the compressed compiled-SFX disk cache. */
    @ApiStatus.Internal
    public @Nullable CompiledSfxCache compiledCache() {
        return compiledCache;
    }

    /** Starts the 50 ms fallback scheduler and background dynamic directory poller. */
    public void start() {
        if (!running || !config.enabled() || !started.compareAndSet(false, true)) {
            return;
        }
        if (!tickAligned) {
            fallbackTask.provide(() -> executor.scheduleAtFixedRate(
                    ExecutionMode.ASYNC,
                    Duration.ofMillis(CompiledSfx.TICK_MILLIS),
                    Duration.ofMillis(CompiledSfx.TICK_MILLIS),
                    this::scheduledFallbackTick
            ));
        }
        if (config.dynamicLoadEnabled() && sharedDirectory != null) {
            long interval = config.dynamicLoadPollIntervalMillis();
            dynamicPollTask.provide(() -> executor.scheduleAtFixedRate(
                    ExecutionMode.VIRTUAL,
                    Duration.ofMillis(interval),
                    Duration.ofMillis(interval),
                    this::pollDynamicSharedDirectory
            ));
        }
    }

    private void pollDynamicSharedDirectory() {
        if (!running || !config.enabled() || !config.dynamicLoadEnabled() || sharedDirectory == null) {
            return;
        }
        if (!dynamicPollInFlight.compareAndSet(false, true)) {
            return;
        }
        loadNewInternal(config.dynamicLoadDebounceMillis(), true)
                .whenComplete((report, ex) -> {
                    dynamicPollInFlight.set(false);
                    if (ex != null) {
                        if (!isCancelledOrRejected(ex) && running) {
                            logger.log(Level.FINE, "[Eidos] Dynamic SFX scan failed.", ex);
                        }
                        return;
                    }
                    if (report != null && report.loaded() > 0) {
                        logger.info("[Eidos] Dynamically loaded " + report.loaded() + " new SFX.");
                    }
                });
    }

    /** Routes tick advancement through Paper's tick-end callback and cancels any fallback timer. */
    public void enableTickAlignedDrains() {
        tickAligned = true;
        fallbackTask.cleanupAndClear(TaskHandle::cancel);
    }

    /** Disables tick-aligned drains at shutdown. */
    public void disableTickAlignedDrains() {
        tickAligned = false;
    }

    /** Main-thread tick-end hook: performs a single-flight CAS and hops immediately to {@link ExecutionMode#ASYNC}. */
    public void onTickEnd() {
        if (!running || !config.enabled()) {
            return;
        }
        maybeEvictIdleDictionary(clockMillis.getAsLong());
        if (activePlaybacks.isEmpty()) {
            return;
        }
        requestAsyncTick();
    }

    private void scheduledFallbackTick() {
        if (!running || !config.enabled() || tickAligned) {
            return;
        }
        maybeEvictIdleDictionary(clockMillis.getAsLong());
        if (activePlaybacks.isEmpty()) {
            return;
        }
        tickNow();
    }

    private void maybeEvictIdleDictionary(long nowMillis) {
        VanillaSoundDictionary dict = this.dictionary;
        if (dict == null || (nowMillis - lastIdleCheckMillis) < 5_000L) {
            return;
        }
        lastIdleCheckMillis = nowMillis;
        dict.evictIfIdle(nowMillis);
    }

    private void requestAsyncTick() {
        if (!drainScheduled.compareAndSet(false, true)) {
            return;
        }
        if (!executor.tryExecute(ExecutionMode.ASYNC, this::runScheduledTick)) {
            drainScheduled.set(false);
        }
    }

    private void runScheduledTick() {
        try {
            tickNow();
        } finally {
            drainScheduled.set(false);
        }
    }

    @Override
    public boolean has(SfxId id) {
        return registry.has(id);
    }

    @Override
    public Optional<SfxInfo> info(SfxId id) {
        return registry.info(id);
    }

    @Override
    public Set<SfxId> ids() {
        return registry.ids();
    }

    @Override
    public CompletableFuture<SfxLoadReport> reload() {
        if (!running || !config.enabled() || sharedDirectory == null) {
            return CompletableFuture.completedFuture(SfxLoadReport.empty());
        }
        failedDynamicStamps.clear();
        SfxRegistry.LoadToken token = registry.beginRuntimeLoad();
        return scanAndCompileDirectory(SfxId.SHARED_NAMESPACE, sharedDirectory, token, true, false, 0L, false)
                .whenComplete((ignored, ex) -> registry.endLoad(token))
                .exceptionally(ex -> {
                    if (isCancelledOrRejected(ex) || !running || token.isCancelled()) {
                        return SfxLoadReport.empty();
                    }
                    logger.log(Level.WARNING, "[Eidos] Shared SFX reload failed.", ex);
                    return SfxLoadReport.empty();
                });
    }

    @Override
    public CompletableFuture<SfxLoadReport> loadNew() {
        if (!running || !config.enabled() || sharedDirectory == null) {
            return CompletableFuture.completedFuture(SfxLoadReport.empty());
        }
        return loadNewInternal(0L, false);
    }

    private CompletableFuture<SfxLoadReport> loadNewInternal(long debounceMillis, boolean respectFailureBackoff) {
        if (!running || !config.enabled() || sharedDirectory == null) {
            return CompletableFuture.completedFuture(SfxLoadReport.empty());
        }
        SfxRegistry.LoadToken token = registry.beginLoad(ScopeId.RUNTIME);
        return scanAndCompileDirectory(SfxId.SHARED_NAMESPACE, sharedDirectory, token, false, true, debounceMillis, respectFailureBackoff)
                .whenComplete((ignored, ex) -> registry.endLoad(token))
                .exceptionally(ex -> {
                    if (isCancelledOrRejected(ex) || !running || token.isCancelled()) {
                        return SfxLoadReport.empty();
                    }
                    logger.log(Level.WARNING, "[Eidos] Dynamic SFX load failed.", ex);
                    return SfxLoadReport.empty();
                });
    }

    /** Scope-owned directory load executed on {@link ExecutionMode#VIRTUAL} with claim-then-check cancellation. */
    public CompletableFuture<SfxLoadReport> loadDirectory(ScopeId owner,
                                                          BooleanSupplier scopeOpenCheck,
                                                          Path directory) {
        Objects.requireNonNull(owner, "owner cannot be null");
        Objects.requireNonNull(scopeOpenCheck, "scopeOpenCheck cannot be null");
        Objects.requireNonNull(directory, "directory cannot be null");

        SfxRegistry.LoadToken token = registry.beginLoad(owner);
        if (!scopeOpenCheck.getAsBoolean()) {
            token.cancel();
            registry.endLoad(token);
            throw new IllegalStateException("Eidos scope '" + owner.name() + "' is closed");
        }
        if (!running || !config.enabled()) {
            registry.endLoad(token);
            return CompletableFuture.completedFuture(SfxLoadReport.empty());
        }

        return scanAndCompileDirectory(owner.name(), directory, token, false, false, 0L, false)
                .whenComplete((ignored, ex) -> registry.endLoad(token));
    }

    /** Scope-owned incremental load queueing only keys absent from the registry, newest files first. */
    public CompletableFuture<SfxLoadReport> loadNew(ScopeId owner,
                                                    BooleanSupplier scopeOpenCheck,
                                                    Path directory) {
        Objects.requireNonNull(owner, "owner cannot be null");
        Objects.requireNonNull(scopeOpenCheck, "scopeOpenCheck cannot be null");
        Objects.requireNonNull(directory, "directory cannot be null");

        SfxRegistry.LoadToken token = registry.beginLoad(owner);
        if (!scopeOpenCheck.getAsBoolean()) {
            token.cancel();
            registry.endLoad(token);
            throw new IllegalStateException("Eidos scope '" + owner.name() + "' is closed");
        }
        if (!running || !config.enabled()) {
            registry.endLoad(token);
            return CompletableFuture.completedFuture(SfxLoadReport.empty());
        }

        return scanAndCompileDirectory(owner.name(), directory, token, false, true, 0L, false)
                .whenComplete((ignored, ex) -> registry.endLoad(token));
    }

    /** Scope-owned single-file load executed on {@link ExecutionMode#VIRTUAL} with claim-then-check cancellation. */
    public CompletableFuture<SfxId> loadFile(ScopeId owner,
                                             BooleanSupplier scopeOpenCheck,
                                             Path file,
                                             @Nullable String relativeName) {
        Objects.requireNonNull(owner, "owner cannot be null");
        Objects.requireNonNull(scopeOpenCheck, "scopeOpenCheck cannot be null");
        Objects.requireNonNull(file, "file cannot be null");
        SfxId id = (relativeName == null)
                ? SfxId.fromFileName(owner.name(), file)
                : SfxId.of(owner.name(), relativeName);

        SfxRegistry.LoadToken token = registry.beginLoad(owner);
        if (!scopeOpenCheck.getAsBoolean()) {
            token.cancel();
            registry.endLoad(token);
            throw new IllegalStateException("Eidos scope '" + owner.name() + "' is closed");
        }
        if (!running || !config.enabled()) {
            registry.endLoad(token);
            return CompletableFuture.failedFuture(new CancellationException("SFX dispatcher is disabled or shut down"));
        }

        try {
            CompletableFuture<SfxId> future = executor.supply(ExecutionMode.VIRTUAL, () -> {
                if (!running || token.isCancelled() || !scopeOpenCheck.getAsBoolean()) {
                    throw new CancellationException("SFX load cancelled");
                }
                CompiledSfx compiled = compileOneFile(id, file, token);
                if (!running || token.isCancelled() || !scopeOpenCheck.getAsBoolean()
                        || !registry.publish(token, compiled)) {
                    throw new CancellationException("SFX load cancelled before publish");
                }
                return id;
            });
            return future.whenComplete((ignored, ex) -> registry.endLoad(token));
        } catch (RejectedExecutionException rejected) {
            token.cancel();
            registry.endLoad(token);
            return CompletableFuture.failedFuture(rejected);
        }
    }

    private CompletableFuture<SfxLoadReport> scanAndCompileDirectory(String namespace,
                                                                     Path directory,
                                                                     SfxRegistry.LoadToken token,
                                                                     boolean replaceRuntime,
                                                                     boolean onlyMissingFromRegistry,
                                                                     long debounceMillis,
                                                                     boolean respectFailureBackoff) {
        boolean isSharedDynamic = onlyMissingFromRegistry && ScopeId.RUNTIME.equals(token.owner());
        CompletableFuture<List<ScanCandidate>> scanFuture;
        try {
            scanFuture = executor.supply(ExecutionMode.VIRTUAL, () -> {
                if (!running || token.isCancelled()) {
                    return List.<ScanCandidate>of();
                }
                return scanDirectory(namespace, directory, onlyMissingFromRegistry, debounceMillis, respectFailureBackoff);
            });
        } catch (RejectedExecutionException rejected) {
            token.cancel();
            return CompletableFuture.completedFuture(SfxLoadReport.empty());
        }

        return scanFuture.thenCompose(candidates -> {
            if (!running || token.isCancelled()) {
                if (replaceRuntime || isSharedDynamic) {
                    return CompletableFuture.completedFuture(SfxLoadReport.empty());
                }
                return CompletableFuture.failedFuture(new CancellationException("SFX directory load cancelled"));
            }
            if (candidates.isEmpty()) {
                if (replaceRuntime) {
                    registry.replaceRuntimeEntries(token, Map.of());
                }
                return CompletableFuture.completedFuture(SfxLoadReport.empty());
            }

            List<CompletableFuture<CompileOutcome>> fileFutures = new ArrayList<>(candidates.size());
            for (ScanCandidate candidate : candidates) {
                if (onlyMissingFromRegistry && registry.has(candidate.id())) {
                    continue;
                }
                CompletableFuture<CompileOutcome> cf = isSharedDynamic
                        ? submitSharedDynamicCandidate(candidate, token)
                        : submitCandidate(candidate, token, replaceRuntime, onlyMissingFromRegistry);
                fileFutures.add(cf);
            }
            if (fileFutures.isEmpty()) {
                return CompletableFuture.completedFuture(SfxLoadReport.empty());
            }

            return CompletableFuture.allOf(fileFutures.toArray(CompletableFuture[]::new))
                    .thenApply(ignored -> assembleReport(fileFutures, token, replaceRuntime));
        });
    }

    private CompletableFuture<CompileOutcome> submitSharedDynamicCandidate(ScanCandidate candidate,
                                                                           SfxRegistry.LoadToken token) {
        CompletableFuture<CompileOutcome> placeholder = new CompletableFuture<>();
        CompletableFuture<CompileOutcome> existing = inFlightDynamic.putIfAbsent(candidate.id(), placeholder);
        if (existing != null) {
            // Already compiling on another overlapping scan; skip duplicating work.
            return CompletableFuture.completedFuture(
                    new CompileOutcome(candidate.id(), candidate.relativePath(), null, null, true));
        }
        CompletableFuture<CompileOutcome> task = submitCandidate(candidate, token, false, true);
        task.whenComplete((outcome, ex) -> {
            inFlightDynamic.remove(candidate.id(), placeholder);
            if (ex != null) {
                placeholder.completeExceptionally(ex);
                return;
            }
            if (outcome != null) {
                if (outcome.compiled() != null) {
                    failedDynamicStamps.remove(candidate.id());
                } else if (!outcome.cancelled() && outcome.failureMessage() != null) {
                    failedDynamicStamps.put(candidate.id(), new FileStamp(candidate.fileSize(), candidate.lastModifiedMillis()));
                }
            }
            placeholder.complete(outcome);
        });
        return task;
    }

    private CompletableFuture<CompileOutcome> submitCandidate(ScanCandidate candidate,
                                                              SfxRegistry.LoadToken token,
                                                              boolean replaceRuntime,
                                                              boolean onlyMissingFromRegistry) {
        try {
            return executor.supply(ExecutionMode.VIRTUAL, () -> {
                if (!running || token.isCancelled()) {
                    return new CompileOutcome(candidate.id(), candidate.relativePath(), null, null, true);
                }
                if (onlyMissingFromRegistry && registry.has(candidate.id())) {
                    return new CompileOutcome(candidate.id(), candidate.relativePath(), null, null, true);
                }
                try {
                    CompiledSfx compiled = compileOneFile(candidate.id(), candidate.file(), token);
                    if (!replaceRuntime) {
                        if (!running || token.isCancelled()) {
                            return new CompileOutcome(candidate.id(), candidate.relativePath(), null, null, true);
                        }
                        boolean ok = onlyMissingFromRegistry
                                ? registry.publishIfAbsent(token, compiled)
                                : registry.publish(token, compiled);
                        if (!ok) {
                            return new CompileOutcome(candidate.id(), candidate.relativePath(), null, null, true);
                        }
                    }
                    return new CompileOutcome(candidate.id(), candidate.relativePath(), compiled, null, false);
                } catch (CancellationException cancelled) {
                    return new CompileOutcome(candidate.id(), candidate.relativePath(), null, null, true);
                } catch (Throwable failure) {
                    String msg = failure.getMessage() != null
                            ? failure.getMessage()
                            : failure.getClass().getSimpleName();
                    return new CompileOutcome(candidate.id(), candidate.relativePath(), null, msg, false);
                }
            }).exceptionally(ex -> {
                if (isCancelledOrRejected(ex) || token.isCancelled() || !running) {
                    return new CompileOutcome(candidate.id(), candidate.relativePath(), null, null, true);
                }
                Throwable cause = ex instanceof CompletionException && ex.getCause() != null ? ex.getCause() : ex;
                String msg = cause.getMessage() != null ? cause.getMessage() : cause.getClass().getSimpleName();
                return new CompileOutcome(candidate.id(), candidate.relativePath(), null, msg, false);
            });
        } catch (RejectedExecutionException rejected) {
            return CompletableFuture.completedFuture(
                    new CompileOutcome(candidate.id(), candidate.relativePath(), null, null, true));
        }
    }

    private SfxLoadReport assembleReport(List<CompletableFuture<CompileOutcome>> fileFutures,
                                         SfxRegistry.LoadToken token,
                                         boolean replaceRuntime) {
        if (!running || token.isCancelled()) {
            if (replaceRuntime) {
                return SfxLoadReport.empty();
            }
            throw new CancellationException("SFX directory load cancelled");
        }

        Map<SfxId, CompiledSfx> compiledMap = new TreeMap<>();
        List<SfxId> loadedIds = new ArrayList<>();
        Map<String, String> failures = new TreeMap<>();

        for (CompletableFuture<CompileOutcome> future : fileFutures) {
            CompileOutcome outcome = future.join();
            if (outcome.cancelled()) {
                continue;
            }
            if (outcome.compiled() != null) {
                compiledMap.put(outcome.id(), outcome.compiled());
                loadedIds.add(outcome.id());
            } else if (outcome.failureMessage() != null) {
                failures.put(outcome.relativePath(), outcome.failureMessage());
            }
        }

        if (replaceRuntime) {
            if (!registry.replaceRuntimeEntries(token, compiledMap)) {
                return SfxLoadReport.empty();
            }
        }
        Collections.sort(loadedIds);
        return new SfxLoadReport(loadedIds.size(), failures.size(), loadedIds, failures);
    }

    private List<ScanCandidate> scanDirectory(String namespace,
                                              Path directory,
                                              boolean onlyMissingFromRegistry,
                                              long debounceMillis,
                                              boolean respectFailureBackoff) throws IOException {
        if (!Files.isDirectory(directory)) {
            return List.of();
        }
        Path root = directory.toAbsolutePath().normalize();
        long nowMillis = clockMillis.getAsLong();
        List<Path> files;
        try (Stream<Path> walk = Files.walk(root)) {
            files = walk
                    .filter(p -> !isExcludedPath(p))
                    .filter(AudioFileDecoder::isSupportedFile)
                    .toList();
        }
        if (files.isEmpty()) {
            return List.of();
        }

        record RawCandidate(SfxId id, int extPriority, String relativePath, Path file,
                            long lastModifiedMillis, long fileSize) {
        }
        List<RawCandidate> raw = new ArrayList<>(files.size());
        for (Path file : files) {
            Path normFile = file.toAbsolutePath().normalize();
            String rel = root.relativize(normFile).toString().replace('\\', '/');
            SfxId id = SfxId.fromRelativePath(namespace, root, normFile);
            long mtime = 0L;
            long size = 0L;
            try {
                mtime = Files.getLastModifiedTime(normFile).toMillis();
            } catch (IOException ignored) {
            }
            try {
                size = Files.size(normFile);
            } catch (IOException ignored) {
            }
            raw.add(new RawCandidate(id, AudioFileDecoder.extensionPriority(normFile), rel, normFile, mtime, size));
        }

        // Deduplicate colliding ids deterministically (.wav > .ogg > .mp3).
        raw.sort(Comparator.comparing(RawCandidate::id)
                .thenComparingInt(RawCandidate::extPriority)
                .thenComparing(RawCandidate::relativePath));

        List<ScanCandidate> deduped = new ArrayList<>(raw.size());
        Map<SfxId, String> chosen = new HashMap<>();
        for (RawCandidate candidate : raw) {
            String prev = chosen.putIfAbsent(candidate.id(), candidate.relativePath());
            if (prev != null) {
                if (!onlyMissingFromRegistry) {
                    logger.warning("[Eidos] SFX id collision for '" + candidate.id() + "': keeping '"
                            + prev + "' and skipping '" + candidate.relativePath() + "'.");
                }
                continue;
            }
            if (onlyMissingFromRegistry && registry.has(candidate.id())) {
                continue;
            }
            if (debounceMillis > 0L && candidate.lastModifiedMillis() > 0L
                    && (nowMillis - candidate.lastModifiedMillis()) < debounceMillis) {
                continue;
            }
            if (respectFailureBackoff) {
                FileStamp priorFailure = failedDynamicStamps.get(candidate.id());
                if (priorFailure != null
                        && priorFailure.size() == candidate.fileSize()
                        && priorFailure.lastModifiedMillis() == candidate.lastModifiedMillis()) {
                    continue;
                }
            }
            deduped.add(new ScanCandidate(
                    candidate.id(), candidate.relativePath(), candidate.file(),
                    candidate.lastModifiedMillis(), candidate.fileSize()));
        }

        // Queue newest-modified files first, tie-broken deterministically by id and relative path.
        deduped.sort(Comparator.comparingLong(ScanCandidate::lastModifiedMillis).reversed()
                .thenComparing(ScanCandidate::id)
                .thenComparing(ScanCandidate::relativePath));
        return deduped;
    }

    private boolean isExcludedPath(Path path) {
        if (excludedScanDirs.isEmpty()) {
            return false;
        }
        Path norm = path.toAbsolutePath().normalize();
        for (Path excluded : excludedScanDirs) {
            if (norm.startsWith(excluded)) {
                return true;
            }
        }
        return false;
    }

    private CompiledSfx compileOneFile(SfxId id, Path file, SfxRegistry.LoadToken token) throws IOException {
        BooleanSupplier cancelled = () -> !running || token.isCancelled();
        if (cancelled.getAsBoolean()) {
            throw new CancellationException("SFX compilation cancelled");
        }
        if (!Files.isRegularFile(file)) {
            throw new IOException("Audio file does not exist: " + file);
        }
        long size = Files.size(file);
        if (size <= 0L) {
            throw new IOException("Audio file is empty: " + file.getFileName());
        }
        if (size > config.maxFileBytes()) {
            throw new IOException("Audio file exceeds maxFileBytes (" + size + " > " + config.maxFileBytes() + ")");
        }
        byte[] bytes = Files.readAllBytes(file);
        if (cancelled.getAsBoolean()) {
            throw new CancellationException("SFX compilation cancelled");
        }
        String sha256 = AudioFileDecoder.sha256Hex(bytes);
        boolean useDict = dictionary != null && config.dictionaryEnabled() && dictionary.ensureInitialized();
        EsdxIndex dictIndex = useDict ? dictionary.index() : null;
        String dictSha = dictIndex != null ? dictIndex.sha256() : "";
        String audioState = useDict ? dictionary.audioState() : "";
        String cacheKey = CompiledSfxCache.computeKey(
                sha256, config.compilationOptionsHash(), dictSha, audioState);

        // Cache hit bypasses decoding, FFT/OMP compilation, and the CPU compilation gate.
        if (compiledCache != null && compiledCache.isEnabled()) {
            CompiledSfx cached = compiledCache.get(cacheKey, id, SfxInstrumentPalette.vanillaHybrid());
            if (cached != null) {
                return cached;
            }
        }

        boolean waitedForGate = !compilationGate.tryAcquire();
        if (waitedForGate) {
            try {
                compilationGate.acquire();
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                throw new CancellationException("SFX compilation interrupted");
            }
        }
        try {
            if (cancelled.getAsBoolean()) {
                throw new CancellationException("SFX compilation cancelled");
            }
            if (waitedForGate && compiledCache != null && compiledCache.isEnabled()) {
                CompiledSfx cached = compiledCache.get(cacheKey, id, SfxInstrumentPalette.vanillaHybrid());
                if (cached != null) {
                    return cached;
                }
            }
            PcmAudio pcm = AudioFileDecoder.decodeBytes(
                    bytes,
                    file.getFileName().toString(),
                    config.maxDurationMillis(),
                    cancelled,
                    logger
            );
            long missedBefore = useDict ? dictionary.missedFetches() : 0L;
            CompiledSfx compiled = useDict
                    ? DictionarySfxCompiler.compile(id, pcm, sha256, config, dictionary, cancelled)
                    : FourierSfxCompiler.compile(id, pcm, sha256, config, SfxInstrumentPalette.vanillaHybrid(), cancelled);
            if (useDict && dictionary.missedFetches() != missedBefore) {
                // Another compilation's miss counts too; the only cost is that this one is compiled again next time.
                logger.warning("[Eidos] Some vanilla recordings could not be downloaded for SFX '" + id
                        + "'; it plays at reduced quality and is compiled again on the next load.");
            } else if (compiledCache != null && compiledCache.isEnabled() && !cancelled.getAsBoolean()) {
                compiledCache.put(cacheKey, compiled);
            }
            return compiled;
        } finally {
            compilationGate.release();
        }
    }

    @Override
    public void dispense(UUID worldId, double x, double y, double z, SfxRequest request, double range) {
        dispense(ScopeId.RUNTIME, null, worldId, x, y, z, request, range);
    }

    /** Scope-owned area playback with claim-then-check against {@code scopeOpenCheck}. */
    public void dispense(ScopeId owner,
                         @Nullable BooleanSupplier scopeOpenCheck,
                         UUID worldId,
                         double x,
                         double y,
                         double z,
                         SfxRequest request,
                         double range) {
        Objects.requireNonNull(owner, "owner cannot be null");
        Objects.requireNonNull(worldId, "worldId cannot be null");
        Objects.requireNonNull(request, "request cannot be null");
        if (scopeOpenCheck != null && !scopeOpenCheck.getAsBoolean()) {
            throw new IllegalStateException("Eidos scope '" + owner.name() + "' is closed");
        }
        if (!running || !config.enabled() || !(range > 0.0d)
                || !Double.isFinite(x) || !Double.isFinite(y) || !Double.isFinite(z)) {
            return;
        }
        CompiledSfx compiled = registry.get(request.id());
        if (compiled == null || compiled.voiceCount() == 0 || compiled.tickCount() == 0) {
            return;
        }
        double effectiveRange = Math.min(range, compiled.maxAudibleRadius(request.volumeScale()));
        if (!(effectiveRange > 0.0d)) {
            return;
        }

        ActivePlayback playback = ActivePlayback.area(
                nextPlaybackId.getAndIncrement(),
                owner,
                compiled,
                request,
                worldId,
                x, y, z,
                range,
                clockMillis.getAsLong()
        );
        if (!tryRegisterPlayback(playback)) {
            droppedPlaybacks.increment();
            return;
        }
        if (scopeOpenCheck != null && !scopeOpenCheck.getAsBoolean()) {
            activePlaybacks.remove(playback.playbackId, playback);
            throw new IllegalStateException("Eidos scope '" + owner.name() + "' is closed");
        }
        if (!running) {
            activePlaybacks.remove(playback.playbackId, playback);
        }
    }

    @Override
    public CompletableFuture<Integer> dispenseTo(Collection<UUID> players,
                                                 UUID worldId,
                                                 double x,
                                                 double y,
                                                 double z,
                                                 SfxRequest request) {
        return dispenseTo(ScopeId.RUNTIME, null, players, worldId, x, y, z, request);
    }

    /** Scope-owned fixed-coordinate targeted playback with claim-then-check against {@code scopeOpenCheck}. */
    public CompletableFuture<Integer> dispenseTo(ScopeId owner,
                                                 @Nullable BooleanSupplier scopeOpenCheck,
                                                 Collection<UUID> players,
                                                 UUID worldId,
                                                 double x,
                                                 double y,
                                                 double z,
                                                 SfxRequest request) {
        Objects.requireNonNull(owner, "owner cannot be null");
        Objects.requireNonNull(players, "players cannot be null");
        Objects.requireNonNull(worldId, "worldId cannot be null");
        Objects.requireNonNull(request, "request cannot be null");
        if (scopeOpenCheck != null && !scopeOpenCheck.getAsBoolean()) {
            throw new IllegalStateException("Eidos scope '" + owner.name() + "' is closed");
        }
        if (!running || !config.enabled() || players.isEmpty()
                || !Double.isFinite(x) || !Double.isFinite(y) || !Double.isFinite(z)) {
            return CompletableFuture.completedFuture(0);
        }
        CompiledSfx compiled = registry.get(request.id());
        if (compiled == null || compiled.voiceCount() == 0 || compiled.tickCount() == 0) {
            return CompletableFuture.completedFuture(0);
        }

        PlayerSpatialIndex.WorldSpatialSnapshot snapshot = spatialIndex.snapshot();
        Set<UUID> targets = ConcurrentHashMap.newKeySet();
        for (UUID pid : players) {
            if (pid != null) {
                PlayerSnapshot pt = snapshot.point(pid);
                if (pt != null && worldId.equals(pt.worldId())) {
                    targets.add(pid);
                }
            }
        }
        if (targets.isEmpty()) {
            return CompletableFuture.completedFuture(0);
        }

        int count = targets.size();
        ActivePlayback playback = ActivePlayback.targetedFixed(
                nextPlaybackId.getAndIncrement(),
                owner,
                compiled,
                request,
                worldId,
                x, y, z,
                targets,
                clockMillis.getAsLong()
        );
        if (!tryRegisterPlayback(playback)) {
            droppedPlaybacks.increment();
            return CompletableFuture.completedFuture(0);
        }
        if (scopeOpenCheck != null && !scopeOpenCheck.getAsBoolean()) {
            activePlaybacks.remove(playback.playbackId, playback);
            throw new IllegalStateException("Eidos scope '" + owner.name() + "' is closed");
        }
        if (!running) {
            activePlaybacks.remove(playback.playbackId, playback);
            return CompletableFuture.completedFuture(0);
        }
        return CompletableFuture.completedFuture(count);
    }

    @Override
    public CompletableFuture<Integer> dispenseTo(Collection<UUID> players, SfxRequest request) {
        return dispenseTo(ScopeId.RUNTIME, null, players, request);
    }

    /** Scope-owned player-following targeted playback with claim-then-check against {@code scopeOpenCheck}. */
    public CompletableFuture<Integer> dispenseTo(ScopeId owner,
                                                 @Nullable BooleanSupplier scopeOpenCheck,
                                                 Collection<UUID> players,
                                                 SfxRequest request) {
        Objects.requireNonNull(owner, "owner cannot be null");
        Objects.requireNonNull(players, "players cannot be null");
        Objects.requireNonNull(request, "request cannot be null");
        if (scopeOpenCheck != null && !scopeOpenCheck.getAsBoolean()) {
            throw new IllegalStateException("Eidos scope '" + owner.name() + "' is closed");
        }
        if (!running || !config.enabled() || players.isEmpty()) {
            return CompletableFuture.completedFuture(0);
        }
        CompiledSfx compiled = registry.get(request.id());
        if (compiled == null || compiled.voiceCount() == 0 || compiled.tickCount() == 0) {
            return CompletableFuture.completedFuture(0);
        }

        PlayerSpatialIndex.WorldSpatialSnapshot snapshot = spatialIndex.snapshot();
        Set<UUID> targets = ConcurrentHashMap.newKeySet();
        for (UUID pid : players) {
            if (pid != null && snapshot.point(pid) != null) {
                targets.add(pid);
            }
        }
        if (targets.isEmpty()) {
            return CompletableFuture.completedFuture(0);
        }

        int count = targets.size();
        ActivePlayback playback = ActivePlayback.targetedFollow(
                nextPlaybackId.getAndIncrement(),
                owner,
                compiled,
                request,
                targets,
                clockMillis.getAsLong()
        );
        if (!tryRegisterPlayback(playback)) {
            droppedPlaybacks.increment();
            return CompletableFuture.completedFuture(0);
        }
        if (scopeOpenCheck != null && !scopeOpenCheck.getAsBoolean()) {
            activePlaybacks.remove(playback.playbackId, playback);
            throw new IllegalStateException("Eidos scope '" + owner.name() + "' is closed");
        }
        if (!running) {
            activePlaybacks.remove(playback.playbackId, playback);
            return CompletableFuture.completedFuture(0);
        }
        return CompletableFuture.completedFuture(count);
    }

    private boolean tryRegisterPlayback(ActivePlayback incoming) {
        if (activePlaybacks.size() >= config.maxActivePlaybacks()
                && !evictLowerPriorityPlayback(incoming.request.priority())) {
            return false;
        }
        activePlaybacks.put(incoming.playbackId, incoming);
        if (activePlaybacks.size() > config.maxActivePlaybacks()
                && !evictLowerPriorityPlayback(incoming.request.priority())
                && activePlaybacks.size() > config.maxActivePlaybacks()) {
            activePlaybacks.remove(incoming.playbackId, incoming);
            return false;
        }
        return true;
    }

    private boolean evictLowerPriorityPlayback(SoundPriority incomingPriority) {
        ActivePlayback victim = null;
        for (ActivePlayback candidate : activePlaybacks.values()) {
            if (candidate.request.priority().ordinal() <= incomingPriority.ordinal()) {
                continue;
            }
            if (victim == null
                    || candidate.request.priority().ordinal() > victim.request.priority().ordinal()
                    || (candidate.request.priority() == victim.request.priority()
                    && candidate.playbackId < victim.playbackId)) {
                victim = candidate;
            }
        }
        return victim != null && activePlaybacks.remove(victim.playbackId, victim);
    }

    /**
     * Engine-only: advances active playbacks against the monotonic wall-clock cursor and delivers at most
     * one coalesced packet bundle per viewer for this tick.
     */
    @ApiStatus.Internal
    public void tickNow() {
        if (!running || !config.enabled()) {
            return;
        }
        long nowQuick = clockMillis.getAsLong();
        maybeEvictIdleDictionary(nowQuick);
        if (activePlaybacks.isEmpty()) {
            return;
        }
        synchronized (tickLock) {
            if (!running || !config.enabled() || activePlaybacks.isEmpty()) {
                return;
            }
            long now = clockMillis.getAsLong();
            PlayerSpatialIndex.WorldSpatialSnapshot snapshot = spatialIndex.snapshot();
            Map<UUID, PlayerSnapshot> players = snapshot.byPlayer();
            synchronized (liveVoicesLock) {
                if (!running) {
                    return;
                }
                liveVoices.keySet().retainAll(players.keySet());
            }

            Map<UUID, List<CandidateVoice>> perViewerCandidates = players.isEmpty()
                    ? Collections.emptyMap()
                    : new LinkedHashMap<>();

            List<ActivePlayback> playbacks = new ArrayList<>(activePlaybacks.values());
            playbacks.sort(Comparator.comparingLong(pb -> pb.playbackId));

            for (ActivePlayback pb : playbacks) {
                if (!activePlaybacks.containsKey(pb.playbackId)) {
                    continue;
                }
                int tickCount = pb.compiled.tickCount();
                if (tickCount <= 0) {
                    activePlaybacks.remove(pb.playbackId, pb);
                    continue;
                }
                long dueTickLong = Math.max(0L, (now - pb.startedAtMillis) / CompiledSfx.TICK_MILLIS);
                if (pb.nextTick > dueTickLong) {
                    continue;
                }

                int firstTickToEmit;
                int lastTickToEmit;
                if ((dueTickLong - pb.nextTick) > 2L) {
                    if (dueTickLong >= tickCount) {
                        pb.nextTick = tickCount;
                        activePlaybacks.remove(pb.playbackId, pb);
                        continue;
                    }
                    firstTickToEmit = (int) dueTickLong;
                    lastTickToEmit = (int) dueTickLong;
                } else {
                    firstTickToEmit = pb.nextTick;
                    lastTickToEmit = (int) Math.min(dueTickLong, tickCount - 1L);
                }

                if (!players.isEmpty() && firstTickToEmit <= lastTickToEmit) {
                    emitPlaybackTicks(pb, firstTickToEmit, lastTickToEmit, snapshot, players, perViewerCandidates);
                }

                pb.nextTick = lastTickToEmit + 1;
                if (pb.nextTick >= tickCount) {
                    activePlaybacks.remove(pb.playbackId, pb);
                }
            }

            if (perViewerCandidates.isEmpty()) {
                return;
            }

            int maxBundle = trafficShaper.config().maxBundlePackets();
            Map<List<Object>, CoalescedEntry> coalescedCache = new HashMap<>();
            boolean anyDelivered = false;

            for (Map.Entry<UUID, List<CandidateVoice>> entry : perViewerCandidates.entrySet()) {
                if (!running) {
                    break;
                }
                UUID viewerId = entry.getKey();
                PlayerSnapshot pt = players.get(viewerId);
                if (pt == null || pt.connectionHandle() == null || !bridge.isHandleConnected(pt.connectionHandle())) {
                    continue;
                }
                Object handle = pt.connectionHandle();
                List<CandidateVoice> candidates = entry.getValue();
                if (candidates.isEmpty()) {
                    continue;
                }

                int currentLiveCount;
                synchronized (liveVoicesLock) {
                    if (!running || !bridge.isHandleConnected(handle) || spatialIndex.point(viewerId) == null) {
                        continue;
                    }
                    LiveVoiceTracker existing = liveVoices.get(viewerId);
                    if (existing != null) {
                        existing.pruneExpired(now);
                        currentLiveCount = existing.size();
                    } else {
                        currentLiveCount = 0;
                    }
                }

                ViewerBackpressure.CongestionLevel level = trafficShaper.backpressure().levelForHandle(handle);
                List<CandidateVoice> selected = selectVoicesForViewer(candidates, level, currentLiveCount);
                if (selected.isEmpty()) {
                    continue;
                }

                selected.sort(Comparator.comparingLong((CandidateVoice v) -> v.playbackId)
                        .thenComparingInt(v -> v.tick)
                        .thenComparingInt(v -> v.voiceIndex));

                List<Object> packets = new ArrayList<>(selected.size());
                PacketPriority bundlePriority = PacketPriority.COSMETIC;
                for (int i = 0; i < selected.size(); i++) {
                    CandidateVoice cv = selected.get(i);
                    packets.add(cv.packet);
                    if (cv.requestPriority == SoundPriority.CRITICAL) {
                        bundlePriority = PacketPriority.CRITICAL;
                    } else if (cv.requestPriority == SoundPriority.IMPORTANT
                            && bundlePriority != PacketPriority.CRITICAL) {
                        bundlePriority = PacketPriority.NORMAL;
                    }
                }

                CoalescedEntry coalesced = coalescedCache.computeIfAbsent(packets, list -> new CoalescedEntry(
                        bridge.coalesceBounded(list, maxBundle),
                        trafficShaper.estimateListBytes(list)
                ));

                if (trafficShaper.tryDeliverPreCoalesced(
                        viewerId, handle, coalesced.chunks(), packets.size(), coalesced.estimatedBytes(), bundlePriority)) {
                    synchronized (liveVoicesLock) {
                        if (running && bridge.isHandleConnected(handle) && spatialIndex.point(viewerId) != null) {
                            LiveVoiceTracker tracker = liveVoices.computeIfAbsent(viewerId, ignored -> new LiveVoiceTracker());
                            tracker.pruneExpired(now);
                            for (int i = 0; i < selected.size(); i++) {
                                CandidateVoice cv = selected.get(i);
                                tracker.record(now + Math.max(20L, cv.sourceDurationMillis));
                            }
                        }
                    }
                    dispatchedPackets.add(packets.size());
                    anyDelivered = true;
                }
            }

            if (anyDelivered) {
                dispatchedFrames.increment();
            }
        }
    }

    private void emitPlaybackTicks(ActivePlayback pb,
                                   int firstTick,
                                   int lastTick,
                                   PlayerSpatialIndex.WorldSpatialSnapshot snapshot,
                                   Map<UUID, PlayerSnapshot> players,
                                   Map<UUID, List<CandidateVoice>> perViewerCandidates) {
        if (pb.mode == PlaybackMode.TARGETED_FOLLOW) {
            emitFollowTicks(pb, firstTick, lastTick, players, perViewerCandidates);
            return;
        }

        List<UUID> eligibleViewers = resolveFixedViewers(pb, snapshot, players);
        if (eligibleViewers.isEmpty()) {
            return;
        }

        CompiledSfx compiled = pb.compiled;
        SfxRequest request = pb.request;
        for (int t = firstTick; t <= lastTick; t++) {
            int start = compiled.tickStart(t);
            int end = compiled.tickEnd(t);
            for (int v = start; v < end; v++) {
                VoiceSpec spec = resolveVoiceSpec(pb, compiled, v, request);
                if (spec == null) {
                    continue;
                }
                Object packet = bridge.createSoundPacketByKey(
                        spec.soundKey,
                        request.category(),
                        pb.x, pb.y, pb.z,
                        spec.volume,
                        spec.pitch,
                        spec.seed
                );
                if (packet == null) {
                    continue;
                }
                int salience = compiled.salience(v);
                double voiceRadiusSq = pb.mode == PlaybackMode.AREA
                        ? spec.audibleRadius * spec.audibleRadius
                        : Double.POSITIVE_INFINITY;
                for (int i = 0; i < eligibleViewers.size(); i++) {
                    UUID pid = eligibleViewers.get(i);
                    if (pb.mode == PlaybackMode.AREA) {
                        PlayerSnapshot pt = players.get(pid);
                        if (pt == null) {
                            continue;
                        }
                        double dx = pt.x() - pb.x;
                        double dy = pt.y() - pb.y;
                        double dz = pt.z() - pb.z;
                        if ((dx * dx + dy * dy + dz * dz) > voiceRadiusSq) {
                            continue;
                        }
                    }
                    perViewerCandidates.computeIfAbsent(pid, ignored -> new ArrayList<>(8))
                            .add(new CandidateVoice(
                                    pb.playbackId, t, v, packet,
                                    request.priority(), salience, spec.sourceDurationMillis
                            ));
                }
            }
        }
    }

    private void emitFollowTicks(ActivePlayback pb,
                                 int firstTick,
                                 int lastTick,
                                 Map<UUID, PlayerSnapshot> players,
                                 Map<UUID, List<CandidateVoice>> perViewerCandidates) {
        if (pb.targetPlayers == null || pb.targetPlayers.isEmpty()) {
            return;
        }
        List<PlayerSnapshot> targets = new ArrayList<>(pb.targetPlayers.size());
        for (UUID pid : pb.targetPlayers) {
            PlayerSnapshot pt = players.get(pid);
            if (pt != null && pt.connectionHandle() != null && bridge.isHandleConnected(pt.connectionHandle())) {
                targets.add(pt);
            }
        }
        if (targets.isEmpty()) {
            return;
        }

        CompiledSfx compiled = pb.compiled;
        SfxRequest request = pb.request;
        for (int t = firstTick; t <= lastTick; t++) {
            int start = compiled.tickStart(t);
            int end = compiled.tickEnd(t);
            for (int v = start; v < end; v++) {
                VoiceSpec spec = resolveVoiceSpec(pb, compiled, v, request);
                if (spec == null) {
                    continue;
                }
                int salience = compiled.salience(v);
                for (int i = 0; i < targets.size(); i++) {
                    PlayerSnapshot pt = targets.get(i);
                    Object packet = bridge.createSoundPacketByKey(
                            spec.soundKey,
                            request.category(),
                            pt.x(), pt.y(), pt.z(),
                            spec.volume,
                            spec.pitch,
                            spec.seed
                    );
                    if (packet != null) {
                        perViewerCandidates.computeIfAbsent(pt.playerId(), ignored -> new ArrayList<>(8))
                                .add(new CandidateVoice(
                                        pb.playbackId, t, v, packet,
                                        request.priority(), salience, spec.sourceDurationMillis
                                ));
                    }
                }
            }
        }
    }

    private List<UUID> resolveFixedViewers(ActivePlayback pb,
                                           PlayerSpatialIndex.WorldSpatialSnapshot snapshot,
                                           Map<UUID, PlayerSnapshot> players) {
        if (pb.mode == PlaybackMode.AREA) {
            boolean pitchShifted = Math.abs(pb.request.pitchShiftSemitones()) >= 1e-4f;
            double effectiveRange = pitchShifted
                    ? pb.range
                    : Math.min(pb.range, pb.compiled.maxAudibleRadius(pb.request.volumeScale()));
            if (!(effectiveRange > 0.0d) || pb.worldId == null) {
                return List.of();
            }
            List<UUID> nearby = snapshot.nearby(pb.worldId, pb.x, pb.y, pb.z, effectiveRange);
            if (nearby.isEmpty()) {
                return List.of();
            }
            List<UUID> connected = new ArrayList<>(nearby.size());
            for (int i = 0; i < nearby.size(); i++) {
                UUID pid = nearby.get(i);
                PlayerSnapshot pt = players.get(pid);
                if (pt != null && pt.connectionHandle() != null && bridge.isHandleConnected(pt.connectionHandle())) {
                    connected.add(pid);
                }
            }
            return connected;
        }

        if (pb.targetPlayers == null || pb.targetPlayers.isEmpty() || pb.worldId == null) {
            return List.of();
        }
        List<UUID> recipients = new ArrayList<>(pb.targetPlayers.size());
        for (UUID pid : pb.targetPlayers) {
            PlayerSnapshot pt = players.get(pid);
            if (pt != null && pb.worldId.equals(pt.worldId())
                    && pt.connectionHandle() != null && bridge.isHandleConnected(pt.connectionHandle())) {
                recipients.add(pid);
            }
        }
        return recipients;
    }

    private @Nullable VoiceSpec resolveVoiceSpec(ActivePlayback pb, CompiledSfx compiled, int voiceIdx, SfxRequest request) {
        float effectiveVol = compiled.volume(voiceIdx) * request.volumeScale();
        if (!(effectiveVol > 0.0f) || !Float.isFinite(effectiveVol)) {
            return null;
        }
        int variantId = compiled.variantId(voiceIdx);
        if (variantId >= 0) {
            if (Math.abs(request.pitchShiftSemitones()) < 1e-4f) {
                return new VoiceSpec(
                        compiled.soundKey(voiceIdx),
                        compiled.pitch(voiceIdx),
                        effectiveVol,
                        compiled.seed(voiceIdx),
                        compiled.sourceDurationMillis(voiceIdx),
                        compiled.voiceAudibleRadius(voiceIdx, request.volumeScale())
                );
            }
            float origEff = ClientSoundMirror.effectivePitch(
                    compiled.pitch(voiceIdx), compiled.soundPitchMultiplier(voiceIdx));
            double shiftFactor = Math.pow(2.0d, request.pitchShiftSemitones() / 12.0d);
            double desiredEff = origEff * shiftFactor;
            if (desiredEff >= ClientSoundMirror.MIN_EFFECTIVE_PITCH
                    && desiredEff <= ClientSoundMirror.MAX_EFFECTIVE_PITCH) {
                float newPacketPitch = ClientSoundMirror.packetPitch(
                        (float) desiredEff, compiled.soundPitchMultiplier(voiceIdx));
                int newDurMs = (int) Math.max(20L, Math.round(
                        compiled.sourceDurationMillis(voiceIdx) * (origEff / desiredEff)));
                return new VoiceSpec(
                        compiled.soundKey(voiceIdx),
                        newPacketPitch,
                        effectiveVol,
                        compiled.seed(voiceIdx),
                        newDurMs,
                        compiled.voiceAudibleRadius(voiceIdx, request.volumeScale())
                );
            }
            EsdxIndex idx = dictionary != null ? dictionary.index() : null;
            int origWaveId = idx != null && variantId < idx.leafCount() ? idx.leafWaveId(variantId) : -1;
            double targetFreqHz = compiled.baseFreqHz(voiceIdx) * shiftFactor;
            DictionarySfxCompiler.RevoicedHit hit = resolveRevoicedCached(pb, idx, origWaveId, targetFreqHz);
            if (hit == null) {
                return null;
            }
            float desiredGain = Math.min(1.0f, effectiveVol * compiled.soundVolumeMultiplier(voiceIdx));
            float newPacketVol = desiredGain / Math.max(1e-4f, hit.leafVolumeMultiplier());
            double newRadius = hit.attenuationDistance() * Math.max(1.0d, desiredGain);
            return new VoiceSpec(
                    hit.soundKey(),
                    hit.packetPitch(),
                    newPacketVol,
                    hit.seed(),
                    hit.sourceDurationMillis(),
                    newRadius
            );
        }

        SfxInstrument compiledInst = compiled.instrument(voiceIdx);
        if (compiledInst.role() == SfxInstrument.Role.TONAL
                && Math.abs(request.pitchShiftSemitones()) >= 1e-4f) {
            double shiftFactor = Math.pow(2.0d, request.pitchShiftSemitones() / 12.0d);
            double targetFreqHz = compiled.baseFreqHz(voiceIdx) * shiftFactor;
            SfxInstrument revoiced = compiled.palette().selectTonal(targetFreqHz, compiled.brightness(voiceIdx));
            if (revoiced == null) {
                return null;
            }
            float effectivePitch = revoiced.pitchForFrequency(targetFreqHz);
            if (revoiced != compiledInst && compiledInst.gainCompensation() > 0.0f) {
                effectiveVol *= (revoiced.gainCompensation() / compiledInst.gainCompensation());
            }
            int durMs = (int) Math.round(revoiced.effectiveDecayMillis(effectivePitch));
            return new VoiceSpec(
                    revoiced.soundKey(),
                    effectivePitch,
                    effectiveVol,
                    compiled.seed(voiceIdx),
                    durMs,
                    16.0d * Math.max(1.0d, effectiveVol)
            );
        }
        float pitch = compiled.pitch(voiceIdx);
        int durMs = (int) Math.round(compiledInst.effectiveDecayMillis(pitch));
        return new VoiceSpec(
                compiledInst.soundKey(),
                pitch,
                effectiveVol,
                compiled.seed(voiceIdx),
                durMs,
                16.0d * Math.max(1.0d, effectiveVol)
        );
    }

    private @Nullable DictionarySfxCompiler.RevoicedHit resolveRevoicedCached(ActivePlayback pb,
                                                                              @Nullable EsdxIndex idx,
                                                                              int origWaveId,
                                                                              double targetFreqHz) {
        if (idx == null || !(targetFreqHz > 0.0d)) {
            return null;
        }
        int qFreq = (int) Math.round(12.0d * (Math.log(targetFreqHz) / Math.log(2.0d)) * 32.0d);
        long key = ((long) origWaveId << 32) | (qFreq & 0xFFFFFFFFL);
        Map<Long, Optional<DictionarySfxCompiler.RevoicedHit>> cache = pb.revoiceCache;
        if (cache == null) {
            cache = new HashMap<>(8);
            pb.revoiceCache = cache;
        }
        Optional<DictionarySfxCompiler.RevoicedHit> cached = cache.get(key);
        if (cached != null) {
            return cached.orElse(null);
        }
        DictionarySfxCompiler.RevoicedHit computed = DictionarySfxCompiler.revoice(
                idx, origWaveId, targetFreqHz, config.subtitlePenalty());
        cache.put(key, Optional.ofNullable(computed));
        return computed;
    }

    private List<CandidateVoice> selectVoicesForViewer(List<CandidateVoice> candidates,
                                                       ViewerBackpressure.CongestionLevel level,
                                                       int currentLiveCount) {
        List<CandidateVoice> critical = new ArrayList<>();
        List<CandidateVoice> nonCritical = new ArrayList<>(candidates.size());
        for (int i = 0; i < candidates.size(); i++) {
            CandidateVoice cv = candidates.get(i);
            if (cv.requestPriority == SoundPriority.CRITICAL) {
                critical.add(cv);
            } else {
                nonCritical.add(cv);
            }
        }

        Comparator<CandidateVoice> rankOrder = Comparator
                .comparingInt((CandidateVoice v) -> v.salience).reversed()
                .thenComparingLong(v -> v.playbackId)
                .thenComparingInt(v -> v.tick)
                .thenComparingInt(v -> v.voiceIndex);

        critical.sort(rankOrder);
        nonCritical.sort(rankOrder);

        int keepNonCritical = switch (level) {
            case GREEN -> nonCritical.size();
            case YELLOW -> nonCritical.isEmpty() ? 0 : Math.max(1, (nonCritical.size() + 1) / 2);
            case RED -> Math.min(nonCritical.size(), 2);
            case CRITICAL -> 0;
        };

        int perTickCap = config.maxVoicesPerViewerPerTick();
        int liveHeadroom = Math.max(0, config.maxEstimatedLiveVoicesPerViewer() - currentLiveCount);

        List<CandidateVoice> selected = new ArrayList<>(Math.min(candidates.size(), perTickCap));
        for (int i = 0; i < critical.size() && selected.size() < perTickCap; i++) {
            selected.add(critical.get(i));
        }
        int nonCritLimit = Math.min(keepNonCritical, liveHeadroom);
        for (int i = 0; i < nonCritLimit && selected.size() < perTickCap; i++) {
            selected.add(nonCritical.get(i));
        }
        return selected;
    }

    /** Cancels all active playbacks owned by {@code owner}. */
    public void cancelOwnedBy(ScopeId owner) {
        if (owner == null) {
            return;
        }
        activePlaybacks.values().removeIf(pb -> pb.owner.equals(owner));
    }

    /** Drops per-viewer live-voice state and removes the departing player from targeted playbacks. */
    public void forgetPlayer(UUID playerId) {
        if (playerId == null) {
            return;
        }
        synchronized (liveVoicesLock) {
            liveVoices.remove(playerId);
        }
        for (ActivePlayback pb : activePlaybacks.values()) {
            if (pb.targetPlayers != null && pb.targetPlayers.remove(playerId) && pb.targetPlayers.isEmpty()) {
                activePlaybacks.remove(pb.playbackId, pb);
            }
        }
    }

    /** Stops scheduling, cancels all active playbacks, closes dictionary caches, and clears registry state. */
    public void shutdown() {
        running = false;
        tickAligned = false;
        fallbackTask.cleanupAndClear(TaskHandle::cancel);
        dynamicPollTask.cleanupAndClear(TaskHandle::cancel);
        inFlightDynamic.clear();
        failedDynamicStamps.clear();
        activePlaybacks.clear();
        synchronized (liveVoicesLock) {
            liveVoices.clear();
        }
        registry.clear();
        if (dictionary != null) {
            dictionary.close();
        }
    }

    /** Engine-only diagnostics: current count of active playbacks. */
    public int activePlaybacks() {
        return activePlaybacks.size();
    }

    /** Engine-only diagnostics: 50 ms playback ticks in which at least one viewer bundle was delivered. */
    public long dispatchedFrames() {
        return dispatchedFrames.sum();
    }

    /** Engine-only diagnostics: total sound packets handed to the traffic shaper. */
    public long dispatchedPackets() {
        return dispatchedPackets.sum();
    }

    /** Engine-only diagnostics: playbacks rejected because {@code maxActivePlaybacks} was reached. */
    public long droppedPlaybacks() {
        return droppedPlaybacks.sum();
    }

    private static boolean isCancelledOrRejected(Throwable ex) {
        Throwable cur = ex;
        while (cur != null) {
            if (cur instanceof CancellationException || cur instanceof RejectedExecutionException) {
                return true;
            }
            cur = cur.getCause();
        }
        return false;
    }
}
