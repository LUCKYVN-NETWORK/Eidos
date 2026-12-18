package me.stella.eidos.effects.sfx.dictionary;

import me.stella.eidos.effects.sfx.codec.ClientDecodedWave;
import me.stella.eidos.platform.bridge.PlatformVersion;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * Engine-only mirror of Minecraft client audio resolution, gain scaling, OpenAL attenuation/limiting,
 * and pitch-coupled resampling.
 */
@ApiStatus.Internal
public final class ClientSoundMirror {

    /**
     * Golden-ratio Weyl multiplier for deterministic variant seed search.
     */
    public static final long SEED_MULTIPLIER = 0x9E3779B97F4A7C15L;
    public static final int DEFAULT_MAX_SEED_ATTEMPTS = 200_000;
    public static final int DEFAULT_ANALYSIS_SAMPLE_RATE = 24_000;
    public static final float MIN_EFFECTIVE_PITCH = 0.5f;
    public static final float MAX_EFFECTIVE_PITCH = 2.0f;
    public static final float SOFT_LIMITER_THRESHOLD = 0.9f;

    /**
     * Client volume clamping behavior across Minecraft versions (MC-98200).
     */
    public enum GainModel {
        /** Minecraft {@code <= 1.21.8}: {@code clamp(instanceVol * categoryVol, 0, 1)}. */
        CLAMP_PRODUCT,
        /** Minecraft {@code >= 1.21.9}: {@code clamp(instanceVol, 0, 1) * clamp(categoryVol, 0, 1)}. */
        CLAMP_THEN_CATEGORY;

        public static GainModel forMcVersion(String mcVersion) {
            if (mcVersion == null || mcVersion.isBlank() || "none".equalsIgnoreCase(mcVersion.trim())) {
                return CLAMP_THEN_CATEGORY;
            }
            try {
                PlatformVersion parsed = PlatformVersion.parse(mcVersion);
                return parsed.major() > 1 || parsed.minor() > 21 || (parsed.minor() == 21 && parsed.key() >= 2109)
                        ? CLAMP_THEN_CATEGORY
                        : CLAMP_PRODUCT;
            } catch (IllegalArgumentException ignored) {
                return CLAMP_THEN_CATEGORY;
            }
        }
    }

    /**
     * Resampling interpolation mode for client-mirror evaluation and A/B comparisons.
     */
    public enum ResampleMode {
        KAISER_SINC,
        CUBIC
    }

    /**
     * Entry type in a Minecraft {@code sounds.json} sound list.
     */
    public enum EntryType {
        FILE,
        EVENT
    }

    /**
     * Immutable sound list entry in a {@code sounds.json} event definition.
     */
    public record SoundEntry(
            String target,
            float volume,
            float pitch,
            int weight,
            EntryType type,
            boolean stream,
            boolean preload,
            int attenuationDistance
    ) {
        public SoundEntry {
            Objects.requireNonNull(target, "target cannot be null");
            Objects.requireNonNull(type, "type cannot be null");
        }

        public static SoundEntry file(String soundPath) {
            return new SoundEntry(soundPath, 1.0f, 1.0f, 1, EntryType.FILE, false, false, 16);
        }

        public static SoundEntry file(String soundPath, float volume, float pitch, int weight, int attenuationDistance) {
            return new SoundEntry(soundPath, volume, pitch, weight, EntryType.FILE, false, false, attenuationDistance);
        }

        public static SoundEntry file(String soundPath, float volume, float pitch, int weight,
                                      int attenuationDistance, boolean stream) {
            return new SoundEntry(soundPath, volume, pitch, weight, EntryType.FILE, stream, false, attenuationDistance);
        }

        public static SoundEntry event(String eventKey, float volume, float pitch, boolean stream) {
            return new SoundEntry(eventKey, volume, pitch, 1, EntryType.EVENT, stream, false, 16);
        }

        public static SoundEntry event(String eventKey, float volume, float pitch, int weight, boolean stream) {
            return new SoundEntry(eventKey, volume, pitch, weight, EntryType.EVENT, stream, false, 16);
        }
    }

    /**
     * Immutable definition of one sound event in {@code sounds.json}.
     */
    public record SoundEventDef(
            String key,
            List<SoundEntry> entries,
            @Nullable String subtitle
    ) {
        public SoundEventDef {
            Objects.requireNonNull(key, "key cannot be null");
            entries = List.copyOf(Objects.requireNonNull(entries, "entries cannot be null"));
        }

        public SoundEventDef(String key, List<SoundEntry> entries) {
            this(key, entries, null);
        }
    }

    /**
     * Fully resolved leaf recording produced by walking a {@code sounds.json} event graph.
     */
    public record ResolvedSound(
            String soundPath,
            float volumeMultiplier,
            float pitchMultiplier,
            int attenuationDistance,
            boolean stream,
            boolean preload,
            int leafIndex
    ) {
        public ResolvedSound {
            Objects.requireNonNull(soundPath, "soundPath cannot be null");
        }
    }

    /**
     * Exact 48-bit LCG matching Minecraft's {@code LegacyRandomSource} ({@code java.util.Random(seed)}).
     */
    public static final class LegacyRandom {
        private static final long MULTIPLIER = 0x5DEECE66DL;
        private static final long ADDEND = 0xBL;
        private static final long MASK = (1L << 48) - 1;

        private long state;

        public LegacyRandom(long seed) {
            setSeed(seed);
        }

        public void setSeed(long seed) {
            this.state = (seed ^ MULTIPLIER) & MASK;
        }

        public int next(int bits) {
            long nextState = (state * MULTIPLIER + ADDEND) & MASK;
            this.state = nextState;
            return (int) (nextState >>> (48 - bits));
        }

        public int nextInt(int bound) {
            if (bound <= 0) {
                throw new IllegalArgumentException("bound must be positive: " + bound);
            }
            int r = next(31);
            int m = bound - 1;
            if ((bound & m) == 0) {
                return (int) ((bound * (long) r) >> 31);
            }
            int u = r;
            while (u - (r = u % bound) + m < 0) {
                u = next(31);
            }
            return r;
        }

        public float nextFloat() {
            return next(24) / ((float) (1 << 24));
        }
    }

    private static final double KAISER_BETA = 6.5d;
    private static final double KAISER_INV_I0 = 1.0d / besselI0(KAISER_BETA);
    private static final int POLYPHASE_PHASES = 256;
    private static final int MAX_POLYPHASE_CACHE_ENTRIES = 32;
    private static final Object POLYPHASE_CACHE_LOCK = new Object();
    private static final Map<Long, double[][]> POLYPHASE_CACHE = new LinkedHashMap<>(MAX_POLYPHASE_CACHE_ENTRIES, 0.75f, true) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<Long, double[][]> eldest) {
            return size() > MAX_POLYPHASE_CACHE_ENTRIES;
        }
    };

    private ClientSoundMirror() {
    }

    public static long seedForAttempt(int attempt) {
        return attempt * SEED_MULTIPLIER;
    }

    /**
     * Resolves a flat entry list deterministically using {@link LegacyRandom}.
     */
    public static @Nullable ResolvedSound resolve(List<SoundEntry> entries, long seed) {
        Objects.requireNonNull(entries, "entries cannot be null");
        if (entries.isEmpty()) {
            return null;
        }
        int totalWeight = 0;
        for (SoundEntry entry : entries) {
            if (entry.type() == EntryType.FILE && entry.weight() > 0) {
                totalWeight += entry.weight();
            }
        }
        if (totalWeight <= 0) {
            return null;
        }
        LegacyRandom random = new LegacyRandom(seed);
        int choice = random.nextInt(totalWeight);
        for (int i = 0; i < entries.size(); i++) {
            SoundEntry entry = entries.get(i);
            if (entry.type() != EntryType.FILE || entry.weight() <= 0) {
                continue;
            }
            choice -= entry.weight();
            if (choice < 0) {
                return new ResolvedSound(
                        entry.target(),
                        entry.volume(),
                        entry.pitch(),
                        entry.attenuationDistance(),
                        entry.stream(),
                        entry.preload(),
                        i
                );
            }
        }
        return null;
    }

    /**
     * Resolves an event in {@code graph} deterministically using {@link LegacyRandom}, including nested
     * {@code type:"event"} references, {@code MultipliedFloats} composition, OR'd stream flags, and cycle guards.
     */
    public static @Nullable ResolvedSound resolve(Map<String, SoundEventDef> graph, String eventKey, long seed) {
        Objects.requireNonNull(graph, "graph cannot be null");
        Objects.requireNonNull(eventKey, "eventKey cannot be null");
        SoundEventDef root = graph.get(eventKey);
        if (root == null) {
            return null;
        }
        LegacyRandom random = new LegacyRandom(seed);
        Set<String> visiting = new HashSet<>();
        visiting.add(eventKey);
        return resolveRecursive(graph, root, random, visiting, 0);
    }

    private static @Nullable ResolvedSound resolveRecursive(Map<String, SoundEventDef> graph,
                                                            SoundEventDef event,
                                                            LegacyRandom random,
                                                            Set<String> visiting,
                                                            int baseLeafOffset) {
        List<SoundEntry> entries = event.entries();
        if (entries.isEmpty()) {
            return null;
        }
        int[] weights = new int[entries.size()];
        int totalWeight = 0;
        for (int i = 0; i < entries.size(); i++) {
            int w = effectiveWeight(graph, entries.get(i), visiting);
            weights[i] = w;
            totalWeight += w;
        }
        if (totalWeight <= 0) {
            return null;
        }
        int choice = random.nextInt(totalWeight);
        int leafCursor = baseLeafOffset;
        for (int i = 0; i < entries.size(); i++) {
            SoundEntry entry = entries.get(i);
            int w = weights[i];
            if (w <= 0) {
                leafCursor += countLeaves(graph, entry, visiting);
                continue;
            }
            choice -= w;
            if (choice < 0) {
                if (entry.type() == EntryType.FILE) {
                    return new ResolvedSound(
                            entry.target(),
                            entry.volume(),
                            entry.pitch(),
                            entry.attenuationDistance(),
                            entry.stream(),
                            entry.preload(),
                            leafCursor
                    );
                }
                SoundEventDef target = graph.get(entry.target());
                if (target == null || !visiting.add(entry.target())) {
                    return null;
                }
                try {
                    ResolvedSound inner = resolveRecursive(graph, target, random, visiting, leafCursor);
                    if (inner == null) {
                        return null;
                    }
                    return new ResolvedSound(
                            inner.soundPath(),
                            inner.volumeMultiplier() * entry.volume(),
                            inner.pitchMultiplier() * entry.pitch(),
                            inner.attenuationDistance(),
                            inner.stream() || entry.stream(),
                            inner.preload(),
                            inner.leafIndex()
                    );
                } finally {
                    visiting.remove(entry.target());
                }
            }
            leafCursor += countLeaves(graph, entry, visiting);
        }
        return null;
    }

    /**
     * Flattens all reachable leaf sounds under {@code eventKey} in declaration DFS order, composing nested
     * multipliers, inner attenuation distances, and OR'd stream flags.
     */
    public static List<ResolvedSound> flattenLeaves(Map<String, SoundEventDef> graph, String eventKey) {
        Objects.requireNonNull(graph, "graph cannot be null");
        Objects.requireNonNull(eventKey, "eventKey cannot be null");
        SoundEventDef root = graph.get(eventKey);
        if (root == null) {
            return List.of();
        }
        List<ResolvedSound> out = new ArrayList<>();
        Set<String> visiting = new HashSet<>();
        visiting.add(eventKey);
        collectLeaves(graph, root, 1.0f, 1.0f, false, visiting, out);
        return out;
    }

    private static void collectLeaves(Map<String, SoundEventDef> graph,
                                      SoundEventDef event,
                                      float volScale,
                                      float pitchScale,
                                      boolean streamInherited,
                                      Set<String> visiting,
                                      List<ResolvedSound> out) {
        for (SoundEntry entry : event.entries()) {
            if (entry.type() == EntryType.FILE) {
                int idx = out.size();
                out.add(new ResolvedSound(
                        entry.target(),
                        entry.volume() * volScale,
                        entry.pitch() * pitchScale,
                        entry.attenuationDistance(),
                        entry.stream() || streamInherited,
                        entry.preload(),
                        idx
                ));
            } else {
                SoundEventDef target = graph.get(entry.target());
                if (target != null && visiting.add(entry.target())) {
                    try {
                        collectLeaves(
                                graph,
                                target,
                                entry.volume() * volScale,
                                entry.pitch() * pitchScale,
                                entry.stream() || streamInherited,
                                visiting,
                                out
                        );
                    } finally {
                        visiting.remove(entry.target());
                    }
                }
            }
        }
    }

    /**
     * Computes the total effective weight of {@code eventKey} across nested {@code type:"event"} references,
     * protecting against cycles.
     */
    public static int totalEventWeight(Map<String, SoundEventDef> graph, String eventKey) {
        Objects.requireNonNull(graph, "graph cannot be null");
        Objects.requireNonNull(eventKey, "eventKey cannot be null");
        SoundEventDef root = graph.get(eventKey);
        if (root == null) {
            return 0;
        }
        Set<String> visiting = new HashSet<>();
        visiting.add(eventKey);
        int sum = 0;
        for (SoundEntry entry : root.entries()) {
            sum += effectiveWeight(graph, entry, visiting);
        }
        return sum;
    }

    private static int effectiveWeight(Map<String, SoundEventDef> graph, SoundEntry entry, Set<String> visiting) {
        if (entry.type() == EntryType.FILE) {
            return Math.max(0, entry.weight());
        }
        SoundEventDef target = graph.get(entry.target());
        if (target == null || !visiting.add(entry.target())) {
            return 0;
        }
        try {
            int sum = 0;
            for (SoundEntry child : target.entries()) {
                sum += effectiveWeight(graph, child, visiting);
            }
            return sum;
        } finally {
            visiting.remove(entry.target());
        }
    }

    private static int countLeaves(Map<String, SoundEventDef> graph, SoundEntry entry, Set<String> visiting) {
        if (entry.type() == EntryType.FILE) {
            return 1;
        }
        SoundEventDef target = graph.get(entry.target());
        if (target == null || !visiting.add(entry.target())) {
            return 0;
        }
        try {
            int total = 0;
            for (SoundEntry child : target.entries()) {
                total += countLeaves(graph, child, visiting);
            }
            return total;
        } finally {
            visiting.remove(entry.target());
        }
    }

    /**
     * Solves a deterministic seed via {@code attempt * 0x9E3779B97F4A7C15L} for a flat list of entries.
     *
     * @throws IllegalArgumentException if {@code targetIndex} is out of bounds or unreachable (zero weight)
     */
    public static long solveSeed(List<SoundEntry> entries, int targetIndex) {
        Objects.requireNonNull(entries, "entries cannot be null");
        if (targetIndex < 0 || targetIndex >= entries.size()) {
            throw new IllegalArgumentException("targetIndex out of bounds: " + targetIndex);
        }
        SoundEntry target = entries.get(targetIndex);
        if (target.type() != EntryType.FILE || target.weight() <= 0) {
            throw new IllegalArgumentException("Target entry at index " + targetIndex + " is not selectable");
        }
        for (int attempt = 0; attempt < DEFAULT_MAX_SEED_ATTEMPTS; attempt++) {
            long seed = seedForAttempt(attempt);
            ResolvedSound resolved = resolve(entries, seed);
            if (resolved != null && resolved.leafIndex() == targetIndex) {
                return seed;
            }
        }
        throw new IllegalStateException("Failed to solve seed for entry index " + targetIndex);
    }

    /**
     * Solves the first non-negative attempt index whose {@link #seedForAttempt(int)} resolves to
     * {@code targetLeafIndex} in {@code graph}, or {@code -1} if unreachable within {@code maxAttempts}.
     */
    public static int solveSeedAttempt(Map<String, SoundEventDef> graph,
                                       String eventKey,
                                       int targetLeafIndex,
                                       int maxAttempts) {
        Objects.requireNonNull(graph, "graph cannot be null");
        Objects.requireNonNull(eventKey, "eventKey cannot be null");
        if (targetLeafIndex < 0 || maxAttempts <= 0) {
            return -1;
        }
        SoundEventDef root = graph.get(eventKey);
        if (root == null) {
            return -1;
        }
        Set<String> visiting = new HashSet<>();
        visiting.add(eventKey);
        int rootWeight = 0;
        for (SoundEntry entry : root.entries()) {
            rootWeight += effectiveWeight(graph, entry, visiting);
        }
        if (rootWeight <= 0) {
            return -1;
        }
        for (int attempt = 0; attempt < maxAttempts; attempt++) {
            ResolvedSound resolved = resolve(graph, eventKey, seedForAttempt(attempt));
            if (resolved != null && resolved.leafIndex() == targetLeafIndex) {
                return attempt;
            }
        }
        return -1;
    }

    /**
     * Solves a deterministic seed for {@code targetLeafIndex} in {@code graph}.
     *
     * @throws IllegalArgumentException if {@code targetLeafIndex} is unreachable
     */
    public static long solveSeed(Map<String, SoundEventDef> graph, String eventKey, int targetLeafIndex) {
        int attempt = solveSeedAttempt(graph, eventKey, targetLeafIndex, DEFAULT_MAX_SEED_ATTEMPTS);
        if (attempt < 0) {
            throw new IllegalArgumentException(
                    "Target leaf " + targetLeafIndex + " is unreachable for event '" + eventKey + "'");
        }
        return seedForAttempt(attempt);
    }

    /**
     * Client {@code SoundEngine.calculatePitch}: {@code clamp(packetPitch * leafPitch, 0.5f, 2.0f)}.
     */
    public static float effectivePitch(float packetPitch, float leafPitch) {
        float product = packetPitch * leafPitch;
        return clamp(product, MIN_EFFECTIVE_PITCH, MAX_EFFECTIVE_PITCH);
    }

    /**
     * Inverse solver returning the raw {@code packetPitch} required to achieve {@code desiredEffectivePitch}
     * after client multiplication by {@code leafPitch} (not pre-clamped to {@code [0.5, 2.0]}).
     */
    public static float packetPitch(float desiredEffectivePitch, float leafPitch) {
        if (!Float.isFinite(leafPitch) || leafPitch <= 0.0f) {
            throw new IllegalArgumentException("leafPitch must be finite and > 0: " + leafPitch);
        }
        float target = clamp(desiredEffectivePitch, MIN_EFFECTIVE_PITCH, MAX_EFFECTIVE_PITCH);
        return target / leafPitch;
    }

    /**
     * Client {@code SoundEngine.calculateVolume} under the selected {@link GainModel}.
     */
    public static float instanceGain(float instanceVolume, float categoryVolume, GainModel model) {
        Objects.requireNonNull(model, "model cannot be null");
        float inst = Float.isFinite(instanceVolume) ? instanceVolume : 0.0f;
        float cat = Float.isFinite(categoryVolume) ? categoryVolume : 0.0f;
        return switch (model) {
            case CLAMP_PRODUCT -> clamp(inst * cat, 0.0f, 1.0f);
            case CLAMP_THEN_CATEGORY -> clamp(inst, 0.0f, 1.0f) * clamp(cat, 0.0f, 1.0f);
        };
    }

    /**
     * Client audible radius: {@code max(instanceVolume, 1.0f) * attenuationDistance}.
     */
    public static float maxDistance(float instanceVolume, int attenuationDistance) {
        float inst = Float.isFinite(instanceVolume) ? instanceVolume : 0.0f;
        return Math.max(inst, 1.0f) * Math.max(0, attenuationDistance);
    }

    /**
     * OpenAL {@code AL_LINEAR_DISTANCE_CLAMPED} gain at Euclidean distance {@code distance}.
     */
    public static float linearAttenuationGain(float instanceVolume,
                                              float categoryVolume,
                                              int attenuationDistance,
                                              double distance,
                                              GainModel model) {
        float g0 = instanceGain(instanceVolume, categoryVolume, model);
        float maxDist = maxDistance(instanceVolume, attenuationDistance);
        if (maxDist <= 0.0f || g0 <= 0.0f) {
            return 0.0f;
        }
        double d = Math.max(0.0d, distance);
        double atten = Math.max(0.0d, Math.min(1.0d, 1.0d - d / maxDist));
        return (float) (g0 * atten);
    }

    /**
     * Soft limiter modeling OpenAL Soft's {@code ALC_OUTPUT_LIMITER_SOFT} above {@code 0.9}.
     */
    public static float softLimit(float sample) {
        if (!Float.isFinite(sample)) {
            return 0.0f;
        }
        float abs = Math.abs(sample);
        if (abs <= SOFT_LIMITER_THRESHOLD) {
            return sample;
        }
        float headroom = 1.0f - SOFT_LIMITER_THRESHOLD;
        double limited = SOFT_LIMITER_THRESHOLD + headroom * Math.tanh((abs - SOFT_LIMITER_THRESHOLD) / headroom);
        return (float) Math.copySign(limited, sample);
    }

    /**
     * Applies {@link #softLimit(float)} in place across {@code samples}.
     */
    public static void applySoftLimiter(float[] samples) {
        Objects.requireNonNull(samples, "samples cannot be null");
        for (int i = 0; i < samples.length; i++) {
            samples[i] = softLimit(samples[i]);
        }
    }

    /**
     * Played wall-clock duration in seconds: {@code nativeFrames / (nativeSampleRate * effectivePitch)}.
     */
    public static double playedDurationSeconds(int nativeFrames, int nativeSampleRate, float effectivePitch) {
        if (nativeFrames <= 0 || nativeSampleRate <= 0 || !(effectivePitch > 0.0f)) {
            return 0.0d;
        }
        return (double) nativeFrames / ((double) nativeSampleRate * (double) effectivePitch);
    }

    /**
     * Single-pass pitch-coupled resampling from {@code wave} directly to {@code targetSampleRate}.
     */
    public static float[] resample(ClientDecodedWave wave,
                                   float effectivePitch,
                                   int targetSampleRate,
                                   ResampleMode mode) {
        Objects.requireNonNull(wave, "wave cannot be null");
        return resample(wave.pcm16Mono(), wave.frameCount(), wave.sampleRate(), effectivePitch, targetSampleRate, mode);
    }

    /**
     * Single-pass pitch-coupled resampling from int16 PCM directly to {@code targetSampleRate}.
     */
    public static float[] resample(short[] nativePcm16,
                                   int frameCount,
                                   int nativeSampleRate,
                                   float effectivePitch,
                                   int targetSampleRate,
                                   ResampleMode mode) {
        Objects.requireNonNull(nativePcm16, "nativePcm16 cannot be null");
        Objects.requireNonNull(mode, "mode cannot be null");
        if (frameCount <= 0 || nativeSampleRate <= 0 || targetSampleRate <= 0 || !(effectivePitch > 0.0f)) {
            return new float[0];
        }
        float[] floats = new float[frameCount];
        for (int i = 0; i < frameCount; i++) {
            floats[i] = nativePcm16[i] * (1.0f / 32768.0f);
        }
        return resample(floats, nativeSampleRate, effectivePitch, targetSampleRate, mode);
    }

    /**
     * Single-pass pitch-coupled resampling from normalized floats directly to {@code targetSampleRate} at
     * ratio {@code targetSampleRate / (nativeSampleRate * effectivePitch)}.
     */
    public static float[] resample(float[] nativeSamples,
                                   int nativeSampleRate,
                                   float effectivePitch,
                                   int targetSampleRate,
                                   ResampleMode mode) {
        Objects.requireNonNull(nativeSamples, "nativeSamples cannot be null");
        Objects.requireNonNull(mode, "mode cannot be null");
        int inLen = nativeSamples.length;
        if (inLen == 0 || nativeSampleRate <= 0 || targetSampleRate <= 0 || !(effectivePitch > 0.0f)) {
            return new float[0];
        }
        double step = ((double) nativeSampleRate * (double) effectivePitch) / (double) targetSampleRate;
        int outLen = Math.max(1, (int) Math.round(inLen / step));
        return switch (mode) {
            case KAISER_SINC -> resampleKaiserPolyphase(nativeSamples, inLen, step, outLen);
            case CUBIC -> resampleCubic(nativeSamples, inLen, step, outLen);
        };
    }

    private static float[] resampleKaiserPolyphase(float[] input, int inLen, double step, int outLen) {
        double rawCutoff = step > 1.0d ? (0.90d / step) : 0.96d;
        long qCutoff = Math.max(1L, Math.round(rawCutoff * 4096.0d));
        double cutoff = qCutoff / 4096.0d;
        int halfWidth = Math.min(96, Math.max(12, (int) Math.ceil(12.0d / cutoff)));
        int taps = halfWidth * 2 + 1;
        double[][] phases = getOrBuildPolyphaseBank(qCutoff, cutoff, halfWidth, taps);

        float[] out = new float[outLen];
        for (int i = 0; i < outLen; i++) {
            double center = i * step;
            int centerIdx = (int) Math.floor(center);
            double frac = center - centerIdx;
            double scaledPhase = frac * POLYPHASE_PHASES;
            int p0 = Math.min(POLYPHASE_PHASES - 1, Math.max(0, (int) Math.floor(scaledPhase)));
            int p1 = p0 + 1;
            double alpha = scaledPhase - p0;
            double[] k0 = phases[p0];
            double[] k1 = phases[p1];

            int base = centerIdx - halfWidth;
            double acc = 0.0d;
            double norm = 0.0d;
            int tStart = base < 0 ? -base : 0;
            int tEnd = base + taps > inLen ? inLen - base : taps;
            for (int t = tStart; t < tEnd; t++) {
                double w = k0[t] + alpha * (k1[t] - k0[t]);
                acc += input[base + t] * w;
                norm += w;
            }
            double sample = norm > 1e-9d ? acc / norm : 0.0d;
            out[i] = (float) Math.max(-1.0d, Math.min(1.0d, sample));
        }
        return out;
    }

    private static double[][] getOrBuildPolyphaseBank(long qCutoff, double cutoff, int halfWidth, int taps) {
        long key = (qCutoff << 16) | (halfWidth & 0xFFFFL);
        synchronized (POLYPHASE_CACHE_LOCK) {
            double[][] cached = POLYPHASE_CACHE.get(key);
            if (cached != null) {
                return cached;
            }
        }
        double[][] built = buildPolyphaseBank(cutoff, halfWidth, taps);
        synchronized (POLYPHASE_CACHE_LOCK) {
            double[][] existing = POLYPHASE_CACHE.get(key);
            if (existing != null) {
                return existing;
            }
            POLYPHASE_CACHE.put(key, built);
            return built;
        }
    }

    private static double[][] buildPolyphaseBank(double cutoff, int halfWidth, int taps) {
        double[][] bank = new double[POLYPHASE_PHASES + 1][taps];
        for (int p = 0; p <= POLYPHASE_PHASES; p++) {
            double frac = (double) p / POLYPHASE_PHASES;
            double[] row = bank[p];
            double sum = 0.0d;
            for (int t = 0; t < taps; t++) {
                int rel = t - halfWidth;
                double dx = rel - frac;
                double r = Math.abs(dx) / halfWidth;
                if (r >= 1.0d) {
                    row[t] = 0.0d;
                    continue;
                }
                double arg = dx * cutoff;
                double sinc = Math.abs(arg) < 1e-8d ? 1.0d : Math.sin(Math.PI * arg) / (Math.PI * arg);
                double win = besselI0(KAISER_BETA * Math.sqrt(Math.max(0.0d, 1.0d - r * r))) * KAISER_INV_I0;
                double w = sinc * win;
                row[t] = w;
                sum += w;
            }
            if (sum > 1e-9d) {
                for (int t = 0; t < taps; t++) {
                    row[t] /= sum;
                }
            }
        }
        return bank;
    }

    private static float[] resampleCubic(float[] input, int inLen, double step, int outLen) {
        float[] out = new float[outLen];
        for (int i = 0; i < outLen; i++) {
            double pos = i * step;
            int idx = (int) Math.floor(pos);
            double t = pos - idx;
            double p0 = sampleClamped(input, inLen, idx - 1);
            double p1 = sampleClamped(input, inLen, idx);
            double p2 = sampleClamped(input, inLen, idx + 1);
            double p3 = sampleClamped(input, inLen, idx + 2);
            double t2 = t * t;
            double t3 = t2 * t;
            double v = 0.5d * ((2.0d * p1)
                    + (-p0 + p2) * t
                    + (2.0d * p0 - 5.0d * p1 + 4.0d * p2 - p3) * t2
                    + (-p0 + 3.0d * p1 - 3.0d * p2 + p3) * t3);
            out[i] = (float) Math.max(-1.0d, Math.min(1.0d, v));
        }
        return out;
    }

    private static double sampleClamped(float[] input, int inLen, int idx) {
        if (idx < 0) {
            return input[0];
        }
        if (idx >= inLen) {
            return input[inLen - 1];
        }
        return input[idx];
    }

    private static double besselI0(double x) {
        double sum = 1.0d;
        double term = 1.0d;
        double halfX = 0.5d * x;
        for (int k = 1; k <= 25; k++) {
            term *= (halfX / k) * (halfX / k);
            sum += term;
            if (term < 1e-14d * sum) {
                break;
            }
        }
        return sum;
    }

    private static float clamp(float value, float min, float max) {
        if (!Float.isFinite(value)) {
            return min;
        }
        return Math.max(min, Math.min(max, value));
    }
}
