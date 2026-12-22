package me.stella.eidos.effects.sfx.dictionary;

import me.stella.eidos.effects.sfx.SfxConfig;
import me.stella.eidos.execution.contract.EngineExecutor;
import me.stella.eidos.platform.bridge.SoundAssetSource;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.Nullable;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Path;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.LongSupplier;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * Engine-only lazy holder for the active Minecraft version's resident {@link EsdxIndex} and
 * {@link WaveBankStore}.
 * <p>
 * Initialization is deferred until the first compilation request on an {@code ASYNC} worker thread
 * (never during {@code onEnable} or on the main thread).
 */
@ApiStatus.Internal
public final class VanillaSoundDictionary implements AutoCloseable {

    private final SoundAssetSource assetSource;
    private final @Nullable Path cacheDir;
    private final SfxConfig config;
    private final @Nullable EngineExecutor executor;
    private final LongSupplier clockMillis;
    private final Logger logger;
    private final @Nullable String expectedMcVersion;

    private final Object initLock = new Object();
    private final AtomicBoolean closed = new AtomicBoolean(false);
    private volatile boolean initialized;
    private volatile @Nullable EsdxIndex index;
    private volatile @Nullable WaveBankStore bankStore;

    public VanillaSoundDictionary(SoundAssetSource assetSource,
                                  @Nullable Path cacheDir,
                                  SfxConfig config,
                                  @Nullable EngineExecutor executor,
                                  LongSupplier clockMillis,
                                  Logger logger) {
        this(assetSource, cacheDir, config, executor, clockMillis, logger, null);
    }

    public VanillaSoundDictionary(SoundAssetSource assetSource,
                                  @Nullable Path cacheDir,
                                  SfxConfig config,
                                  @Nullable EngineExecutor executor,
                                  LongSupplier clockMillis,
                                  Logger logger,
                                  @Nullable String expectedMcVersion) {
        this.assetSource = Objects.requireNonNull(assetSource, "assetSource cannot be null");
        this.cacheDir = cacheDir;
        this.config = Objects.requireNonNull(config, "config cannot be null");
        this.executor = executor;
        this.clockMillis = Objects.requireNonNull(clockMillis, "clockMillis cannot be null");
        this.logger = Objects.requireNonNull(logger, "logger cannot be null");
        this.expectedMcVersion = (expectedMcVersion == null || expectedMcVersion.isBlank())
                ? null
                : expectedMcVersion.trim();
    }

    /**
     * Direct constructor for tests and offline embedding with an already-loaded {@link EsdxIndex} and
     * {@link WaveBankStore}.
     */
    public VanillaSoundDictionary(EsdxIndex index,
                                  WaveBankStore bankStore,
                                  SfxConfig config,
                                  LongSupplier clockMillis,
                                  Logger logger) {
        this.assetSource = SoundAssetSource.NONE;
        this.cacheDir = bankStore.bankPath() != null ? bankStore.bankPath().getParent() : null;
        this.config = Objects.requireNonNull(config, "config cannot be null");
        this.executor = null;
        this.clockMillis = Objects.requireNonNull(clockMillis, "clockMillis cannot be null");
        this.logger = Objects.requireNonNull(logger, "logger cannot be null");
        this.expectedMcVersion = null;
        this.index = Objects.requireNonNull(index, "index cannot be null");
        this.bankStore = Objects.requireNonNull(bankStore, "bankStore cannot be null");
        this.initialized = true;
    }

    /**
     * Lazily loads {@code vanilla.esdx} and opens/extracts the disk {@code .eswb} wave bank on first call.
     *
     * @return {@code true} if a dictionary index is loaded and ready
     */
    public boolean ensureInitialized() {
        if (closed.get() || !config.dictionaryEnabled()) {
            return false;
        }
        if (initialized) {
            return index != null;
        }
        synchronized (initLock) {
            if (initialized) {
                return index != null;
            }
            if (closed.get()) {
                return false;
            }
            try {
                if (!assetSource.isAvailable()) {
                    initialized = true;
                    return false;
                }
                EsdxIndex loaded;
                try (InputStream in = assetSource.openIndex()) {
                    if (in == null) {
                        initialized = true;
                        return false;
                    }
                    loaded = EsdxReader.read(in);
                }
                String requiredVersion = expectedMcVersion;
                if (requiredVersion == null) {
                    String sourceVer = assetSource.mcVersion();
                    if (sourceVer != null && !sourceVer.isBlank() && !"none".equalsIgnoreCase(sourceVer.trim())) {
                        requiredVersion = sourceVer.trim();
                    }
                }
                if (requiredVersion != null && !requiredVersion.equals(loaded.mcVersion())) {
                    logger.warning("[Eidos] Vanilla SFX dictionary MC version mismatch (expected=" + requiredVersion
                            + ", loaded=" + loaded.mcVersion() + "); falling back to basic palette.");
                    this.index = null;
                    this.bankStore = null;
                    this.initialized = true;
                    return false;
                }
                WaveBankStore store;
                try (InputStream bankStream = assetSource.openBundledBank()) {
                    store = new WaveBankStore(
                            loaded,
                            cacheDir,
                            bankStream,
                            config.fetchVanillaAudio(),
                            config.dictionaryFetchMode(),
                            config.dictionaryCdnBaseUrl(),
                            config.l1CacheBytes(),
                            config.l2CacheBytes(),
                            config.idleEvictMillis(),
                            executor,
                            clockMillis,
                            logger
                    );
                }
                if (closed.get()) {
                    store.close();
                    this.initialized = true;
                    return false;
                }
                this.index = loaded;
                this.bankStore = store;
                this.initialized = true;
                store.startEagerFetchIfConfigured();
                logger.info("[Eidos] Loaded vanilla SFX dictionary (mc=" + loaded.mcVersion()
                        + ", events=" + loaded.eventCount()
                        + ", waves=" + loaded.waveCount()
                        + ", sha=" + loaded.sha16Prefix() + ").");
                return true;
            } catch (IOException | RuntimeException ex) {
                logger.log(Level.WARNING, "[Eidos] Failed to load vanilla SFX dictionary; falling back to basic palette.", ex);
                this.index = null;
                this.bankStore = null;
                this.initialized = true;
                return false;
            }
        }
    }

    public boolean isInitialized() {
        return initialized;
    }

    public @Nullable EsdxIndex index() {
        return index;
    }

    public @Nullable WaveBankStore bankStore() {
        return bankStore;
    }

    /** {@link WaveBankStore#audioState()} of the loaded bank, or an empty string without one. */
    public String audioState() {
        WaveBankStore store = bankStore;
        return store != null ? store.audioState() : "";
    }

    /** {@link WaveBankStore#missedFetches()} of the loaded bank, or {@code 0} without one. */
    public long missedFetches() {
        WaveBankStore store = bankStore;
        return store != null ? store.missedFetches() : 0L;
    }

    public boolean isBankComplete() {
        WaveBankStore store = bankStore;
        return store != null && store.isBankComplete();
    }

    public void evictIfIdle(long nowMillis) {
        WaveBankStore store = bankStore;
        if (store != null) {
            store.evictIfIdle(nowMillis);
        }
    }

    @Override
    public void close() {
        if (!closed.compareAndSet(false, true)) {
            return;
        }
        WaveBankStore store;
        synchronized (initLock) {
            store = this.bankStore;
            this.bankStore = null;
            this.index = null;
            this.initialized = true;
        }
        if (store != null) {
            store.close();
        }
    }
}
