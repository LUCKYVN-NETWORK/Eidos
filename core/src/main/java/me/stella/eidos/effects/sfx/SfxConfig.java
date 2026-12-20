package me.stella.eidos.effects.sfx;

import me.stella.eidos.effects.sfx.dictionary.ClientSoundMirror;
import me.stella.eidos.effects.sfx.dictionary.WaveBankStore;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.FileConfiguration;
import org.jetbrains.annotations.ApiStatus;

import java.util.Locale;
import java.util.Objects;

/**
 * Immutable configuration for Eidos's Fourier SFX synthesis and playback engine.
 * <p>
 * Out-of-range values are clamped so misconfigured files degrade safely rather than exhausting memory or
 * saturating client OpenAL voices.
 * <p>
 * <b>Experimental:</b> synthesized SFX options and defaults may change in future releases.
 */
@ApiStatus.Experimental
public final class SfxConfig {

    public static final boolean DEFAULT_ENABLED = true;
    public static final String DEFAULT_DIRECTORY = "sfx";
    public static final int DEFAULT_MAX_ACTIVE_PLAYBACKS = 128;
    public static final int DEFAULT_MAX_VOICES_PER_VIEWER_PER_TICK = 8;
    public static final int DEFAULT_MAX_ESTIMATED_LIVE_VOICES_PER_VIEWER = 64;
    public static final int DEFAULT_MAX_CONCURRENT_COMPILATIONS = 2;
    public static final long DEFAULT_MAX_DURATION_MILLIS = 30_000L;
    public static final long DEFAULT_MAX_FILE_BYTES = 16L * 1024L * 1024L;
    public static final int DEFAULT_MAX_TONAL_VOICES_PER_TICK = 4;
    public static final int DEFAULT_MAX_PERCUSSIVE_VOICES_PER_TICK = 2;
    public static final boolean DEFAULT_QUANTIZE_SEMITONES = true;
    public static final float DEFAULT_NOISE_FLOOR_DB = -48.0f;
    public static final float DEFAULT_TRANSIENT_SENSITIVITY = 1.0f;

    public static final boolean DEFAULT_DICTIONARY_ENABLED = true;
    public static final boolean DEFAULT_FETCH_VANILLA_AUDIO = false;
    public static final WaveBankStore.FetchMode DEFAULT_FETCH_MODE = WaveBankStore.FetchMode.LAZY;
    public static final String DEFAULT_CDN_BASE_URL = WaveBankStore.DEFAULT_CDN_BASE_URL;
    public static final float DEFAULT_SUBTITLE_PENALTY = 0.15f;
    public static final int DEFAULT_L1_CACHE_MB = 32;
    public static final int DEFAULT_L2_CACHE_MB = 16;
    public static final int DEFAULT_IDLE_EVICT_SECONDS = 60;
    public static final ClientSoundMirror.ResampleMode DEFAULT_RESAMPLE_MODE = ClientSoundMirror.ResampleMode.KAISER_SINC;

    public static final boolean DEFAULT_CACHE_ENABLED = true;
    public static final int DEFAULT_CACHE_MAX_ENTRIES = 2048;
    public static final int DEFAULT_CACHE_MAX_MB = 64;
    public static final boolean DEFAULT_DYNAMIC_LOAD_ENABLED = true;
    public static final long DEFAULT_DYNAMIC_LOAD_POLL_INTERVAL_MILLIS = 2_000L;
    public static final long DEFAULT_DYNAMIC_LOAD_DEBOUNCE_MILLIS = 500L;

    private final boolean enabled;
    private final String directory;
    private final int maxActivePlaybacks;
    private final int maxVoicesPerViewerPerTick;
    private final int maxEstimatedLiveVoicesPerViewer;
    private final int maxConcurrentCompilations;
    private final long maxDurationMillis;
    private final long maxFileBytes;
    private final int maxTonalVoicesPerTick;
    private final int maxPercussiveVoicesPerTick;
    private final boolean quantizeSemitones;
    private final float noiseFloorDb;
    private final float transientSensitivity;

    private final boolean dictionaryEnabled;
    private final boolean fetchVanillaAudio;
    private final WaveBankStore.FetchMode dictionaryFetchMode;
    private final String dictionaryCdnBaseUrl;
    private final float subtitlePenalty;
    private final int l1CacheMb;
    private final int l2CacheMb;
    private final int idleEvictSeconds;
    private final ClientSoundMirror.ResampleMode resampleMode;

    private final boolean cacheEnabled;
    private final int cacheMaxEntries;
    private final int cacheMaxMb;
    private final boolean dynamicLoadEnabled;
    private final long dynamicLoadPollIntervalMillis;
    private final long dynamicLoadDebounceMillis;

    private SfxConfig(Builder builder) {
        this.enabled = builder.enabled;
        String dir = builder.directory == null ? DEFAULT_DIRECTORY : builder.directory.trim();
        this.directory = dir.isEmpty() ? DEFAULT_DIRECTORY : dir;
        this.maxActivePlaybacks = clamp(builder.maxActivePlaybacks, 1, 4096);
        this.maxVoicesPerViewerPerTick = clamp(builder.maxVoicesPerViewerPerTick, 1, 32);
        this.maxEstimatedLiveVoicesPerViewer = clamp(builder.maxEstimatedLiveVoicesPerViewer, 8, 200);
        this.maxConcurrentCompilations = clamp(builder.maxConcurrentCompilations, 1, 16);
        this.maxDurationMillis = Math.max(500L, Math.min(180_000L, builder.maxDurationMillis));
        this.maxFileBytes = Math.max(64L * 1024L, Math.min(64L * 1024L * 1024L, builder.maxFileBytes));
        this.maxTonalVoicesPerTick = clamp(builder.maxTonalVoicesPerTick, 1, 8);
        this.maxPercussiveVoicesPerTick = clamp(builder.maxPercussiveVoicesPerTick, 0, 4);
        this.quantizeSemitones = builder.quantizeSemitones;
        float nf = Float.isFinite(builder.noiseFloorDb) ? builder.noiseFloorDb : DEFAULT_NOISE_FLOOR_DB;
        this.noiseFloorDb = Math.max(-80.0f, Math.min(-15.0f, nf));
        float ts = Float.isFinite(builder.transientSensitivity) ? builder.transientSensitivity : DEFAULT_TRANSIENT_SENSITIVITY;
        this.transientSensitivity = Math.max(0.0f, Math.min(2.0f, ts));

        this.dictionaryEnabled = builder.dictionaryEnabled;
        this.fetchVanillaAudio = builder.fetchVanillaAudio;
        this.dictionaryFetchMode = Objects.requireNonNull(builder.dictionaryFetchMode, "dictionaryFetchMode");
        String cdn = builder.dictionaryCdnBaseUrl == null ? DEFAULT_CDN_BASE_URL : builder.dictionaryCdnBaseUrl.trim();
        this.dictionaryCdnBaseUrl = cdn.isEmpty() ? DEFAULT_CDN_BASE_URL : cdn;
        float sp = Float.isFinite(builder.subtitlePenalty) ? builder.subtitlePenalty : DEFAULT_SUBTITLE_PENALTY;
        this.subtitlePenalty = Math.max(0.0f, Math.min(0.95f, sp));
        this.l1CacheMb = clamp(builder.l1CacheMb, 0, 512);
        this.l2CacheMb = clamp(builder.l2CacheMb, 0, 512);
        this.idleEvictSeconds = clamp(builder.idleEvictSeconds, 5, 3600);
        this.resampleMode = Objects.requireNonNull(builder.resampleMode, "resampleMode");

        this.cacheEnabled = builder.cacheEnabled;
        this.cacheMaxEntries = clamp(builder.cacheMaxEntries, 16, 100_000);
        this.cacheMaxMb = clamp(builder.cacheMaxMb, 1, 2048);
        this.dynamicLoadEnabled = builder.dynamicLoadEnabled;
        this.dynamicLoadPollIntervalMillis = Math.max(250L, Math.min(300_000L, builder.dynamicLoadPollIntervalMillis));
        this.dynamicLoadDebounceMillis = Math.max(0L, Math.min(30_000L, builder.dynamicLoadDebounceMillis));
    }

    private static int clamp(int value, int min, int max) {
        return Math.max(min, Math.min(max, value));
    }

    /** @return the default configuration */
    public static SfxConfig defaults() {
        return builder().build();
    }

    /** @return a mutable builder initialized to the defaults */
    public static Builder builder() {
        return new Builder();
    }

    /**
     * Reads {@code effects.sfx.*} from {@code yaml}, falling back to defaults when missing.
     *
     * @param yaml plugin configuration, or {@code null} for defaults
     * @return the parsed configuration
     */
    public static SfxConfig fromYaml(FileConfiguration yaml) {
        if (yaml == null) {
            return defaults();
        }
        ConfigurationSection section = yaml.getConfigurationSection("effects.sfx");
        if (section == null) {
            return defaults();
        }
        Builder b = builder()
                .enabled(section.getBoolean("enabled", DEFAULT_ENABLED))
                .directory(section.getString("directory", DEFAULT_DIRECTORY))
                .maxActivePlaybacks(section.getInt("max-active-playbacks", DEFAULT_MAX_ACTIVE_PLAYBACKS))
                .maxVoicesPerViewerPerTick(section.getInt("max-voices-per-viewer-per-tick", DEFAULT_MAX_VOICES_PER_VIEWER_PER_TICK))
                .maxEstimatedLiveVoicesPerViewer(section.getInt("max-live-voices-per-viewer", DEFAULT_MAX_ESTIMATED_LIVE_VOICES_PER_VIEWER))
                .maxConcurrentCompilations(section.getInt("max-concurrent-compilations", DEFAULT_MAX_CONCURRENT_COMPILATIONS))
                .maxDurationMillis(section.getLong("max-duration-millis", DEFAULT_MAX_DURATION_MILLIS))
                .maxFileBytes(section.getLong("max-file-bytes", DEFAULT_MAX_FILE_BYTES))
                .maxTonalVoicesPerTick(section.getInt("max-tonal-voices-per-tick", DEFAULT_MAX_TONAL_VOICES_PER_TICK))
                .maxPercussiveVoicesPerTick(section.getInt("max-percussive-voices-per-tick", DEFAULT_MAX_PERCUSSIVE_VOICES_PER_TICK))
                .quantizeSemitones(section.getBoolean("quantize-semitones", DEFAULT_QUANTIZE_SEMITONES))
                .noiseFloorDb((float) section.getDouble("noise-floor-db", DEFAULT_NOISE_FLOOR_DB))
                .transientSensitivity((float) section.getDouble("transient-sensitivity", DEFAULT_TRANSIENT_SENSITIVITY));

        ConfigurationSection dict = section.getConfigurationSection("dictionary");
        if (dict != null) {
            b.dictionaryEnabled(dict.getBoolean("enabled", DEFAULT_DICTIONARY_ENABLED))
                    .fetchVanillaAudio(dict.getBoolean("fetch-vanilla-audio", DEFAULT_FETCH_VANILLA_AUDIO))
                    .dictionaryFetchMode(parseFetchMode(dict.getString("fetch-mode")))
                    .dictionaryCdnBaseUrl(dict.getString("cdn-base-url", DEFAULT_CDN_BASE_URL))
                    .subtitlePenalty((float) dict.getDouble("subtitle-penalty", DEFAULT_SUBTITLE_PENALTY))
                    .l1CacheMb(dict.getInt("l1-cache-mb", DEFAULT_L1_CACHE_MB))
                    .l2CacheMb(dict.getInt("l2-cache-mb", DEFAULT_L2_CACHE_MB))
                    .idleEvictSeconds(dict.getInt("idle-evict-seconds", DEFAULT_IDLE_EVICT_SECONDS))
                    .resampleMode(parseResampleMode(dict.getString("resample-mode")));
        }

        ConfigurationSection cache = section.getConfigurationSection("cache");
        if (cache != null) {
            b.cacheEnabled(cache.getBoolean("enabled", DEFAULT_CACHE_ENABLED))
                    .cacheMaxEntries(cache.getInt("max-entries", DEFAULT_CACHE_MAX_ENTRIES))
                    .cacheMaxMb(cache.getInt("max-mb", DEFAULT_CACHE_MAX_MB));
        }

        ConfigurationSection dynamicLoad = section.getConfigurationSection("dynamic-load");
        if (dynamicLoad != null) {
            b.dynamicLoadEnabled(dynamicLoad.getBoolean("enabled", DEFAULT_DYNAMIC_LOAD_ENABLED))
                    .dynamicLoadPollIntervalMillis(dynamicLoad.getLong("poll-interval-millis", DEFAULT_DYNAMIC_LOAD_POLL_INTERVAL_MILLIS))
                    .dynamicLoadDebounceMillis(dynamicLoad.getLong("debounce-millis", DEFAULT_DYNAMIC_LOAD_DEBOUNCE_MILLIS));
        }
        return b.build();
    }

    private static WaveBankStore.FetchMode parseFetchMode(String raw) {
        if (raw == null || raw.isBlank()) {
            return DEFAULT_FETCH_MODE;
        }
        try {
            return WaveBankStore.FetchMode.valueOf(raw.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException ignored) {
            return DEFAULT_FETCH_MODE;
        }
    }

    private static ClientSoundMirror.ResampleMode parseResampleMode(String raw) {
        if (raw == null || raw.isBlank()) {
            return DEFAULT_RESAMPLE_MODE;
        }
        try {
            return ClientSoundMirror.ResampleMode.valueOf(raw.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException ignored) {
            return DEFAULT_RESAMPLE_MODE;
        }
    }

    /** @return whether shared SFX loading and playback are enabled */
    public boolean enabled() {
        return enabled;
    }

    /** @return folder name relative to Eidos's data directory holding shared audio files */
    public String directory() {
        return directory;
    }

    /** @return global cap on concurrent active SFX playbacks */
    public int maxActivePlaybacks() {
        return maxActivePlaybacks;
    }

    /** @return maximum synthesized voices delivered to any one viewer per 50 ms tick */
    public int maxVoicesPerViewerPerTick() {
        return maxVoicesPerViewerPerTick;
    }

    /** @return maximum estimated simultaneously ringing voices per viewer before shedding */
    public int maxEstimatedLiveVoicesPerViewer() {
        return maxEstimatedLiveVoicesPerViewer;
    }

    /** @return maximum concurrent audio decode and FFT compile tasks */
    public int maxConcurrentCompilations() {
        return maxConcurrentCompilations;
    }

    /** @return maximum decoded audio clip duration in milliseconds */
    public long maxDurationMillis() {
        return maxDurationMillis;
    }

    /** @return maximum source audio file size in bytes */
    public long maxFileBytes() {
        return maxFileBytes;
    }

    /** @return maximum tonal voices synthesized per 50 ms tick */
    public int maxTonalVoicesPerTick() {
        return maxTonalVoicesPerTick;
    }

    /** @return maximum percussive or broadband noise voices synthesized per 50 ms tick */
    public int maxPercussiveVoicesPerTick() {
        return maxPercussiveVoicesPerTick;
    }

    /** @return whether tonal fundamentals snap to 12-TET semitones */
    public boolean quantizeSemitones() {
        return quantizeSemitones;
    }

    /** @return minimum relative dBFS gate below clip reference */
    public float noiseFloorDb() {
        return noiseFloorDb;
    }

    /** @return multiplier controlling percussive and noise voice sensitivity; {@code 0} disables percussion */
    public float transientSensitivity() {
        return transientSensitivity;
    }

    /** @return whether the version-matched vanilla SFX dictionary compiler is enabled */
    public boolean dictionaryEnabled() {
        return dictionaryEnabled;
    }

    /** @return whether missing vanilla Ogg assets may be fetched sparsely from the configured CDN */
    public boolean fetchVanillaAudio() {
        return fetchVanillaAudio;
    }

    /** @return sparse CDN fetch mode ({@code LAZY} or {@code EAGER}) */
    public WaveBankStore.FetchMode dictionaryFetchMode() {
        return dictionaryFetchMode;
    }

    /** @return base URL for vanilla asset object downloads */
    public String dictionaryCdnBaseUrl() {
        return dictionaryCdnBaseUrl;
    }

    /** @return ranking penalty applied to dictionary sound events that carry client subtitles */
    public float subtitlePenalty() {
        return subtitlePenalty;
    }

    /** @return L1 decoded native PCM cache capacity in bytes */
    public long l1CacheBytes() {
        return (long) l1CacheMb * 1024L * 1024L;
    }

    /** @return L2 pitched STFT atom cache capacity in bytes */
    public long l2CacheBytes() {
        return (long) l2CacheMb * 1024L * 1024L;
    }

    /** @return idle eviction threshold for dictionary caches in milliseconds */
    public long idleEvictMillis() {
        return (long) idleEvictSeconds * 1000L;
    }

    /** @return client-mirror resampling interpolation mode */
    public ClientSoundMirror.ResampleMode resampleMode() {
        return resampleMode;
    }

    /** @return whether compiled SFX sequences are persisted in the compressed disk cache */
    public boolean cacheEnabled() {
        return cacheEnabled;
    }

    /** @return maximum number of entries retained in the compiled SFX disk cache */
    public int cacheMaxEntries() {
        return cacheMaxEntries;
    }

    /** @return maximum disk budget in bytes for the compiled SFX cache */
    public long cacheMaxBytes() {
        return (long) cacheMaxMb * 1024L * 1024L;
    }

    /** @return whether background polling automatically compiles and registers new shared audio files */
    public boolean dynamicLoadEnabled() {
        return dynamicLoadEnabled;
    }

    /** @return interval between background scans of the shared SFX folder in milliseconds */
    public long dynamicLoadPollIntervalMillis() {
        return dynamicLoadPollIntervalMillis;
    }

    /** @return minimum quiet age in milliseconds before a newly written file is picked up by background polling */
    public long dynamicLoadDebounceMillis() {
        return dynamicLoadDebounceMillis;
    }

    /**
     * Fingerprint of compilation-affecting parameters, used to track compiler compatibility.
     *
     * @return deterministic parameter hash
     */
    public long compilationOptionsHash() {
        return Objects.hash(
                maxDurationMillis,
                maxTonalVoicesPerTick,
                maxPercussiveVoicesPerTick,
                quantizeSemitones,
                Float.floatToRawIntBits(noiseFloorDb),
                Float.floatToRawIntBits(transientSensitivity),
                dictionaryEnabled,
                Float.floatToRawIntBits(subtitlePenalty),
                resampleMode.ordinal()
        );
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) {
            return true;
        }
        if (!(o instanceof SfxConfig that)) {
            return false;
        }
        return enabled == that.enabled
                && maxActivePlaybacks == that.maxActivePlaybacks
                && maxVoicesPerViewerPerTick == that.maxVoicesPerViewerPerTick
                && maxEstimatedLiveVoicesPerViewer == that.maxEstimatedLiveVoicesPerViewer
                && maxConcurrentCompilations == that.maxConcurrentCompilations
                && maxDurationMillis == that.maxDurationMillis
                && maxFileBytes == that.maxFileBytes
                && maxTonalVoicesPerTick == that.maxTonalVoicesPerTick
                && maxPercussiveVoicesPerTick == that.maxPercussiveVoicesPerTick
                && quantizeSemitones == that.quantizeSemitones
                && Float.compare(noiseFloorDb, that.noiseFloorDb) == 0
                && Float.compare(transientSensitivity, that.transientSensitivity) == 0
                && dictionaryEnabled == that.dictionaryEnabled
                && fetchVanillaAudio == that.fetchVanillaAudio
                && dictionaryFetchMode == that.dictionaryFetchMode
                && Float.compare(subtitlePenalty, that.subtitlePenalty) == 0
                && l1CacheMb == that.l1CacheMb
                && l2CacheMb == that.l2CacheMb
                && idleEvictSeconds == that.idleEvictSeconds
                && resampleMode == that.resampleMode
                && cacheEnabled == that.cacheEnabled
                && cacheMaxEntries == that.cacheMaxEntries
                && cacheMaxMb == that.cacheMaxMb
                && dynamicLoadEnabled == that.dynamicLoadEnabled
                && dynamicLoadPollIntervalMillis == that.dynamicLoadPollIntervalMillis
                && dynamicLoadDebounceMillis == that.dynamicLoadDebounceMillis
                && directory.equals(that.directory)
                && dictionaryCdnBaseUrl.equals(that.dictionaryCdnBaseUrl);
    }

    @Override
    public int hashCode() {
        return Objects.hash(enabled, directory, maxActivePlaybacks, maxVoicesPerViewerPerTick,
                maxEstimatedLiveVoicesPerViewer, maxConcurrentCompilations, maxDurationMillis,
                maxFileBytes, maxTonalVoicesPerTick, maxPercussiveVoicesPerTick, quantizeSemitones,
                noiseFloorDb, transientSensitivity, dictionaryEnabled, fetchVanillaAudio,
                dictionaryFetchMode, dictionaryCdnBaseUrl, subtitlePenalty, l1CacheMb, l2CacheMb,
                idleEvictSeconds, resampleMode, cacheEnabled, cacheMaxEntries, cacheMaxMb,
                dynamicLoadEnabled, dynamicLoadPollIntervalMillis, dynamicLoadDebounceMillis);
    }

    /** Mutable builder for {@link SfxConfig}. */
    public static final class Builder {
        private boolean enabled = DEFAULT_ENABLED;
        private String directory = DEFAULT_DIRECTORY;
        private int maxActivePlaybacks = DEFAULT_MAX_ACTIVE_PLAYBACKS;
        private int maxVoicesPerViewerPerTick = DEFAULT_MAX_VOICES_PER_VIEWER_PER_TICK;
        private int maxEstimatedLiveVoicesPerViewer = DEFAULT_MAX_ESTIMATED_LIVE_VOICES_PER_VIEWER;
        private int maxConcurrentCompilations = DEFAULT_MAX_CONCURRENT_COMPILATIONS;
        private long maxDurationMillis = DEFAULT_MAX_DURATION_MILLIS;
        private long maxFileBytes = DEFAULT_MAX_FILE_BYTES;
        private int maxTonalVoicesPerTick = DEFAULT_MAX_TONAL_VOICES_PER_TICK;
        private int maxPercussiveVoicesPerTick = DEFAULT_MAX_PERCUSSIVE_VOICES_PER_TICK;
        private boolean quantizeSemitones = DEFAULT_QUANTIZE_SEMITONES;
        private float noiseFloorDb = DEFAULT_NOISE_FLOOR_DB;
        private float transientSensitivity = DEFAULT_TRANSIENT_SENSITIVITY;

        private boolean dictionaryEnabled = DEFAULT_DICTIONARY_ENABLED;
        private boolean fetchVanillaAudio = DEFAULT_FETCH_VANILLA_AUDIO;
        private WaveBankStore.FetchMode dictionaryFetchMode = DEFAULT_FETCH_MODE;
        private String dictionaryCdnBaseUrl = DEFAULT_CDN_BASE_URL;
        private float subtitlePenalty = DEFAULT_SUBTITLE_PENALTY;
        private int l1CacheMb = DEFAULT_L1_CACHE_MB;
        private int l2CacheMb = DEFAULT_L2_CACHE_MB;
        private int idleEvictSeconds = DEFAULT_IDLE_EVICT_SECONDS;
        private ClientSoundMirror.ResampleMode resampleMode = DEFAULT_RESAMPLE_MODE;

        private boolean cacheEnabled = DEFAULT_CACHE_ENABLED;
        private int cacheMaxEntries = DEFAULT_CACHE_MAX_ENTRIES;
        private int cacheMaxMb = DEFAULT_CACHE_MAX_MB;
        private boolean dynamicLoadEnabled = DEFAULT_DYNAMIC_LOAD_ENABLED;
        private long dynamicLoadPollIntervalMillis = DEFAULT_DYNAMIC_LOAD_POLL_INTERVAL_MILLIS;
        private long dynamicLoadDebounceMillis = DEFAULT_DYNAMIC_LOAD_DEBOUNCE_MILLIS;

        private Builder() {
        }

        public Builder enabled(boolean enabled) {
            this.enabled = enabled;
            return this;
        }

        public Builder directory(String directory) {
            this.directory = Objects.requireNonNull(directory, "directory cannot be null");
            return this;
        }

        public Builder maxActivePlaybacks(int maxActivePlaybacks) {
            this.maxActivePlaybacks = maxActivePlaybacks;
            return this;
        }

        public Builder maxVoicesPerViewerPerTick(int maxVoicesPerViewerPerTick) {
            this.maxVoicesPerViewerPerTick = maxVoicesPerViewerPerTick;
            return this;
        }

        public Builder maxEstimatedLiveVoicesPerViewer(int maxEstimatedLiveVoicesPerViewer) {
            this.maxEstimatedLiveVoicesPerViewer = maxEstimatedLiveVoicesPerViewer;
            return this;
        }

        public Builder maxConcurrentCompilations(int maxConcurrentCompilations) {
            this.maxConcurrentCompilations = maxConcurrentCompilations;
            return this;
        }

        public Builder maxDurationMillis(long maxDurationMillis) {
            this.maxDurationMillis = maxDurationMillis;
            return this;
        }

        public Builder maxFileBytes(long maxFileBytes) {
            this.maxFileBytes = maxFileBytes;
            return this;
        }

        public Builder maxTonalVoicesPerTick(int maxTonalVoicesPerTick) {
            this.maxTonalVoicesPerTick = maxTonalVoicesPerTick;
            return this;
        }

        public Builder maxPercussiveVoicesPerTick(int maxPercussiveVoicesPerTick) {
            this.maxPercussiveVoicesPerTick = maxPercussiveVoicesPerTick;
            return this;
        }

        public Builder quantizeSemitones(boolean quantizeSemitones) {
            this.quantizeSemitones = quantizeSemitones;
            return this;
        }

        public Builder noiseFloorDb(float noiseFloorDb) {
            this.noiseFloorDb = noiseFloorDb;
            return this;
        }

        public Builder transientSensitivity(float transientSensitivity) {
            this.transientSensitivity = transientSensitivity;
            return this;
        }

        public Builder dictionaryEnabled(boolean dictionaryEnabled) {
            this.dictionaryEnabled = dictionaryEnabled;
            return this;
        }

        public Builder fetchVanillaAudio(boolean fetchVanillaAudio) {
            this.fetchVanillaAudio = fetchVanillaAudio;
            return this;
        }

        public Builder dictionaryFetchMode(WaveBankStore.FetchMode dictionaryFetchMode) {
            this.dictionaryFetchMode = Objects.requireNonNull(dictionaryFetchMode, "dictionaryFetchMode cannot be null");
            return this;
        }

        public Builder dictionaryCdnBaseUrl(String dictionaryCdnBaseUrl) {
            this.dictionaryCdnBaseUrl = Objects.requireNonNull(dictionaryCdnBaseUrl, "dictionaryCdnBaseUrl cannot be null");
            return this;
        }

        public Builder subtitlePenalty(float subtitlePenalty) {
            this.subtitlePenalty = subtitlePenalty;
            return this;
        }

        public Builder l1CacheMb(int l1CacheMb) {
            this.l1CacheMb = l1CacheMb;
            return this;
        }

        public Builder l2CacheMb(int l2CacheMb) {
            this.l2CacheMb = l2CacheMb;
            return this;
        }

        public Builder idleEvictSeconds(int idleEvictSeconds) {
            this.idleEvictSeconds = idleEvictSeconds;
            return this;
        }

        public Builder resampleMode(ClientSoundMirror.ResampleMode resampleMode) {
            this.resampleMode = Objects.requireNonNull(resampleMode, "resampleMode cannot be null");
            return this;
        }

        public Builder cacheEnabled(boolean cacheEnabled) {
            this.cacheEnabled = cacheEnabled;
            return this;
        }

        public Builder cacheMaxEntries(int cacheMaxEntries) {
            this.cacheMaxEntries = cacheMaxEntries;
            return this;
        }

        public Builder cacheMaxMb(int cacheMaxMb) {
            this.cacheMaxMb = cacheMaxMb;
            return this;
        }

        public Builder dynamicLoadEnabled(boolean dynamicLoadEnabled) {
            this.dynamicLoadEnabled = dynamicLoadEnabled;
            return this;
        }

        public Builder dynamicLoadPollIntervalMillis(long dynamicLoadPollIntervalMillis) {
            this.dynamicLoadPollIntervalMillis = dynamicLoadPollIntervalMillis;
            return this;
        }

        public Builder dynamicLoadDebounceMillis(long dynamicLoadDebounceMillis) {
            this.dynamicLoadDebounceMillis = dynamicLoadDebounceMillis;
            return this;
        }

        public SfxConfig build() {
            return new SfxConfig(this);
        }
    }
}
