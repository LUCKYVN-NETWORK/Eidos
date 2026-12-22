package me.stella.eidos.effects.sfx.dictionary;

import me.stella.eidos.effects.sfx.codec.ClientDecodedWave;
import me.stella.eidos.effects.sfx.codec.OggVorbisDecoderSupport;
import me.stella.eidos.execution.contract.EngineExecutor;
import me.stella.eidos.execution.contract.ExecutionMode;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.Nullable;

import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.channels.FileChannel;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.util.HexFormat;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Semaphore;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLongArray;
import java.util.concurrent.atomic.LongAdder;
import java.util.function.BooleanSupplier;
import java.util.function.LongSupplier;
import java.util.logging.Level;
import java.util.logging.Logger;
import java.util.stream.Stream;

/**
 * Engine-only disk-backed {@code .eswb} wave bank store with {@link FileChannel} positional reads,
 * atomic {@code .eswb.bits} sidecar persistence, bounded lazy/eager sparse CDN fetch, byte-weighted L1/L2 LRUs,
 * single-flight decode deduplication, and zero-timer idle eviction.
 */
@ApiStatus.Internal
public final class WaveBankStore implements AutoCloseable {

    public static final String DEFAULT_CDN_BASE_URL = "https://resources.download.minecraft.net";
    public static final long DEFAULT_L1_BYTES = 32L * 1024L * 1024L;
    public static final long DEFAULT_L2_BYTES = 16L * 1024L * 1024L;
    public static final long DEFAULT_IDLE_EVICT_MILLIS = 60_000L;
    public static final int DEFAULT_MAX_FETCH_CONCURRENCY = 8;
    public static final Duration DEFAULT_FETCH_TIMEOUT = Duration.ofSeconds(5);

    private static final int BITS_MAGIC = 0x53544942; // "BITS"

    public enum FetchMode {
        LAZY,
        EAGER
    }

    /**
     * Byte-weighted pitched STFT band-power atom cached in L2.
     */
    public record PitchedAtom(
            int waveId,
            int pitchSixteenthSemitone,
            float effectivePitch,
            int tickCount,
            float[] bandPowerTicks,
            float totalEnergy
    ) {
        public long heapBytes() {
            return (long) bandPowerTicks.length * Float.BYTES + 48L;
        }
    }

    private record L1Entry(ClientDecodedWave wave, long bytes) {
    }

    private record L2Entry(PitchedAtom atom, long bytes) {
    }

    private final EsdxIndex index;
    private final @Nullable Path cacheDir;
    private final @Nullable Path bankPath;
    private final @Nullable Path bitsPath;
    private final boolean fetchVanillaAudio;
    private final FetchMode fetchMode;
    private final String cdnBaseUrl;
    private final Duration fetchTimeout;
    private final long maxL1Bytes;
    private final long maxL2Bytes;
    private final long idleEvictMillis;
    private final LongSupplier clockMillis;
    private final @Nullable EngineExecutor executor;
    private final Logger logger;

    private final Object l1Lock = new Object();
    private final LinkedHashMap<Integer, L1Entry> l1Cache = new LinkedHashMap<>(64, 0.75f, true);
    private long l1Bytes;

    private final Object l2Lock = new Object();
    private final LinkedHashMap<Long, L2Entry> l2Cache = new LinkedHashMap<>(128, 0.75f, true);
    private long l2Bytes;

    private final ConcurrentHashMap<Integer, CompletableFuture<ClientDecodedWave>> inFlightDecodes = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<Integer, CompletableFuture<Boolean>> inFlightFetches = new ConcurrentHashMap<>();
    private final Semaphore fetchGate = new Semaphore(DEFAULT_MAX_FETCH_CONCURRENCY);
    private final LongAdder missedFetches = new LongAdder();
    private final Object bitsWriteLock = new Object();
    private final Object channelWriteLock = new Object();

    private final AtomicLongArray availabilityBits;
    private final AtomicBoolean closed = new AtomicBoolean(false);
    private final AtomicBoolean eagerStarted = new AtomicBoolean(false);

    private volatile @Nullable FileChannel bankChannel;
    private volatile boolean bankReadOnly;
    private volatile @Nullable HttpClient httpClient;
    private volatile @Nullable ExecutorService ownedVirtualPool;
    private volatile long lastAccessMillis;

    public WaveBankStore(EsdxIndex index,
                         @Nullable Path cacheDir,
                         @Nullable InputStream bundledBankStream,
                         boolean fetchVanillaAudio,
                         FetchMode fetchMode,
                         String cdnBaseUrl,
                         long maxL1Bytes,
                         long maxL2Bytes,
                         long idleEvictMillis,
                         @Nullable EngineExecutor executor,
                         LongSupplier clockMillis,
                         Logger logger) throws IOException {
        this(index, cacheDir, bundledBankStream, fetchVanillaAudio, fetchMode, cdnBaseUrl,
                DEFAULT_FETCH_TIMEOUT, maxL1Bytes, maxL2Bytes, idleEvictMillis, executor, clockMillis, logger);
    }

    public WaveBankStore(EsdxIndex index,
                         @Nullable Path cacheDir,
                         @Nullable InputStream bundledBankStream,
                         boolean fetchVanillaAudio,
                         FetchMode fetchMode,
                         String cdnBaseUrl,
                         Duration fetchTimeout,
                         long maxL1Bytes,
                         long maxL2Bytes,
                         long idleEvictMillis,
                         @Nullable EngineExecutor executor,
                         LongSupplier clockMillis,
                         Logger logger) throws IOException {
        this.index = Objects.requireNonNull(index, "index cannot be null");
        this.cacheDir = cacheDir == null ? null : cacheDir.toAbsolutePath().normalize();
        this.fetchVanillaAudio = fetchVanillaAudio;
        this.fetchMode = Objects.requireNonNull(fetchMode, "fetchMode cannot be null");
        String base = (cdnBaseUrl == null || cdnBaseUrl.isBlank()) ? DEFAULT_CDN_BASE_URL : cdnBaseUrl.trim();
        this.cdnBaseUrl = base.endsWith("/") ? base.substring(0, base.length() - 1) : base;
        this.fetchTimeout = fetchTimeout == null ? DEFAULT_FETCH_TIMEOUT : fetchTimeout;
        this.maxL1Bytes = Math.max(0L, maxL1Bytes);
        this.maxL2Bytes = Math.max(0L, maxL2Bytes);
        this.idleEvictMillis = Math.max(1000L, idleEvictMillis);
        this.executor = executor;
        this.clockMillis = Objects.requireNonNull(clockMillis, "clockMillis cannot be null");
        this.logger = Objects.requireNonNull(logger, "logger cannot be null");
        this.lastAccessMillis = clockMillis.getAsLong();

        int words = Math.max(1, (index.waveCount() + 63) / 64);
        this.availabilityBits = new AtomicLongArray(words);

        if (this.cacheDir != null && index.waveCount() > 0) {
            String prefix = index.mcVersion() + "-" + index.sha16Prefix();
            this.bankPath = this.cacheDir.resolve(prefix + ".eswb");
            this.bitsPath = this.cacheDir.resolve(prefix + ".eswb.bits");
            Files.createDirectories(this.cacheDir);
            cleanupStaleFiles(prefix);
            initializeBankStorage(bundledBankStream);
        } else {
            if (bundledBankStream != null) {
                bundledBankStream.close();
            }
            this.bankPath = null;
            this.bitsPath = null;
        }
    }

    /**
     * Starts eager background fetching on the virtual lane if configured with {@link FetchMode#EAGER}.
     */
    public void startEagerFetchIfConfigured() {
        if (closed.get() || !fetchVanillaAudio || fetchMode != FetchMode.EAGER || bankChannel == null || bankReadOnly) {
            return;
        }
        if (!eagerStarted.compareAndSet(false, true)) {
            return;
        }
        runOnVirtual(() -> {
            int n = index.waveCount();
            for (int w = 0; w < n && !closed.get(); w++) {
                if (!isWaveAvailable(w)) {
                    ensureWavePresent(w);
                }
            }
        });
    }

    public EsdxIndex index() {
        return index;
    }

    public @Nullable Path bankPath() {
        return bankPath;
    }

    public @Nullable Path bitsPath() {
        return bitsPath;
    }

    public boolean isClosed() {
        return closed.get();
    }

    public long l1CacheBytes() {
        synchronized (l1Lock) {
            return l1Bytes;
        }
    }

    public long l2CacheBytes() {
        synchronized (l2Lock) {
            return l2Bytes;
        }
    }

    public boolean isWaveAvailable(int waveId) {
        if (waveId < 0 || waveId >= index.waveCount()) {
            return false;
        }
        int word = waveId >>> 6;
        long mask = 1L << (waveId & 63);
        return (availabilityBits.get(word) & mask) != 0L;
    }

    public int availableWaveCount() {
        int count = 0;
        int n = index.waveCount();
        for (int i = 0; i < n; i++) {
            if (isWaveAvailable(i)) {
                count++;
            }
        }
        return count;
    }

    public boolean isBankComplete() {
        int n = index.waveCount();
        return n > 0 && availableWaveCount() == n;
    }

    /**
     * Names the recordings a compilation can use, as part of the compiled cache key: {@code "audio"} when every
     * recording is present or can be fetched, {@code "descriptors"} when none is, and otherwise a hash of the
     * ones present in a bank that no longer grows.
     */
    public String audioState() {
        if (closed.get() || bankChannel == null) {
            return "descriptors";
        }
        if (isBankComplete() || canFetch()) {
            return "audio";
        }
        int words = availabilityBits.length();
        ByteBuffer bits = ByteBuffer.allocate(words * Long.BYTES).order(ByteOrder.LITTLE_ENDIAN);
        boolean any = false;
        for (int i = 0; i < words; i++) {
            long word = availabilityBits.get(i);
            any |= word != 0L;
            bits.putLong(word);
        }
        return any ? "partial:" + HexFormat.of().formatHex(sha1(bits.array())) : "descriptors";
    }

    private boolean canFetch() {
        return fetchVanillaAudio && !bankReadOnly && bankChannel != null;
    }

    /**
     * How many wave requests so far found the recording absent although fetching is enabled. A compilation during
     * which this rose used descriptors where it should have used audio, so its result must not be cached.
     */
    public long missedFetches() {
        return missedFetches.sum();
    }

    /**
     * Zero-timer idle eviction hook called periodically from {@code PacketSfxDispatcher}'s central tick.
     */
    public void evictIfIdle(long nowMillis) {
        if (closed.get()) {
            return;
        }
        if ((nowMillis - lastAccessMillis) < idleEvictMillis) {
            return;
        }
        synchronized (l1Lock) {
            l1Cache.clear();
            l1Bytes = 0L;
        }
        synchronized (l2Lock) {
            l2Cache.clear();
            l2Bytes = 0L;
        }
    }

    /**
     * Returns a decoded native wave from L1, disk {@code FileChannel}, or lazy CDN fetch, deduplicating
     * concurrent requests for the same {@code waveId}. Returns {@code null} when unavailable or on soft failure.
     */
    public @Nullable ClientDecodedWave getOrDecodeWave(int waveId, BooleanSupplier cancelled) {
        ClientDecodedWave wave = getOrDecode(waveId, cancelled);
        if (wave == null && canFetch() && waveId >= 0 && waveId < index.waveCount()
                && !isWaveAvailable(waveId)) {
            missedFetches.increment();
        }
        return wave;
    }

    private @Nullable ClientDecodedWave getOrDecode(int waveId, BooleanSupplier cancelled) {
        if (closed.get() || waveId < 0 || waveId >= index.waveCount()) {
            return null;
        }
        if (cancelled != null && cancelled.getAsBoolean()) {
            throw new CancellationException("Wave decode cancelled");
        }
        lastAccessMillis = clockMillis.getAsLong();

        ClientDecodedWave cached = getL1(waveId);
        if (cached != null) {
            return cached;
        }
        if (bankChannel == null) {
            return null;
        }

        CompletableFuture<ClientDecodedWave> created = new CompletableFuture<>();
        CompletableFuture<ClientDecodedWave> existing = inFlightDecodes.putIfAbsent(waveId, created);
        if (existing != null) {
            try {
                ClientDecodedWave joined = existing.join();
                if (cancelled != null && cancelled.getAsBoolean()) {
                    throw new CancellationException("Wave decode cancelled");
                }
                return closed.get() ? null : joined;
            } catch (CancellationException ce) {
                if (cancelled != null && cancelled.getAsBoolean()) {
                    throw ce;
                }
                return null;
            } catch (CompletionException ce) {
                return null;
            }
        }

        try {
            if (closed.get()) {
                created.cancel(false);
                return null;
            }
            ClientDecodedWave decoded = loadAndDecodeUncached(waveId);
            if (decoded != null && !closed.get()) {
                putL1(waveId, decoded);
            }
            created.complete(decoded);
            if (cancelled != null && cancelled.getAsBoolean()) {
                throw new CancellationException("Wave decode cancelled");
            }
            return closed.get() ? null : decoded;
        } catch (CancellationException ce) {
            created.cancel(false);
            if (cancelled != null && cancelled.getAsBoolean()) {
                throw ce;
            }
            return null;
        } catch (Throwable failure) {
            created.complete(null);
            return null;
        } finally {
            inFlightDecodes.remove(waveId, created);
        }
    }

    /**
     * Looks up a cached pitched STFT atom in L2 by {@code (waveId, pitchSixteenthSemitone)}.
     */
    public @Nullable PitchedAtom getPitchedAtom(int waveId, int pitchSixteenthSemitone) {
        if (closed.get()) {
            return null;
        }
        lastAccessMillis = clockMillis.getAsLong();
        long key = atomKey(waveId, pitchSixteenthSemitone);
        synchronized (l2Lock) {
            L2Entry entry = l2Cache.get(key);
            return entry != null ? entry.atom() : null;
        }
    }

    /**
     * Stores a pitched STFT atom in the byte-weighted L2 LRU.
     */
    public void putPitchedAtom(PitchedAtom atom) {
        Objects.requireNonNull(atom, "atom cannot be null");
        if (closed.get() || maxL2Bytes <= 0L) {
            return;
        }
        lastAccessMillis = clockMillis.getAsLong();
        long bytes = atom.heapBytes();
        if (bytes > maxL2Bytes) {
            return;
        }
        long key = atomKey(atom.waveId(), atom.pitchSixteenthSemitone());
        synchronized (l2Lock) {
            if (closed.get()) {
                return;
            }
            L2Entry prev = l2Cache.put(key, new L2Entry(atom, bytes));
            if (prev != null) {
                l2Bytes -= prev.bytes();
            }
            l2Bytes += bytes;
            evictL2Locked();
        }
    }

    private static long atomKey(int waveId, int pitchSixteenth) {
        return ((long) waveId << 32) | (pitchSixteenth & 0xFFFFFFFFL);
    }

    private @Nullable ClientDecodedWave getL1(int waveId) {
        synchronized (l1Lock) {
            L1Entry entry = l1Cache.get(waveId);
            return entry != null ? entry.wave() : null;
        }
    }

    private void putL1(int waveId, ClientDecodedWave wave) {
        if (maxL1Bytes <= 0L) {
            return;
        }
        long bytes = wave.heapBytes();
        if (bytes > maxL1Bytes) {
            return;
        }
        synchronized (l1Lock) {
            if (closed.get()) {
                return;
            }
            L1Entry prev = l1Cache.put(waveId, new L1Entry(wave, bytes));
            if (prev != null) {
                l1Bytes -= prev.bytes();
            }
            l1Bytes += bytes;
            evictL1Locked();
        }
    }

    private void evictL1Locked() {
        if (l1Bytes <= maxL1Bytes) {
            return;
        }
        Iterator<Map.Entry<Integer, L1Entry>> it = l1Cache.entrySet().iterator();
        while (l1Bytes > maxL1Bytes && it.hasNext()) {
            L1Entry eldest = it.next().getValue();
            l1Bytes -= eldest.bytes();
            it.remove();
        }
    }

    private void evictL2Locked() {
        if (l2Bytes <= maxL2Bytes) {
            return;
        }
        Iterator<Map.Entry<Long, L2Entry>> it = l2Cache.entrySet().iterator();
        while (l2Bytes > maxL2Bytes && it.hasNext()) {
            L2Entry eldest = it.next().getValue();
            l2Bytes -= eldest.bytes();
            it.remove();
        }
    }

    private @Nullable ClientDecodedWave loadAndDecodeUncached(int waveId) {
        if (closed.get()) {
            return null;
        }
        if (!isWaveAvailable(waveId)) {
            if (!fetchVanillaAudio || !ensureWavePresent(waveId)) {
                return null;
            }
        }
        FileChannel ch = bankChannel;
        if (ch == null || !ch.isOpen() || closed.get()) {
            return null;
        }
        int len = index.waveBankLength(waveId);
        long off = index.waveBankOffset(waveId);
        if (len <= 0 || off < EsdxFormat.ESWB_HEADER_BYTES) {
            return null;
        }
        byte[] oggBytes = new byte[len];
        ByteBuffer dst = ByteBuffer.wrap(oggBytes);
        long cursor = off;
        try {
            while (dst.hasRemaining()) {
                if (closed.get()) {
                    return null;
                }
                int read = ch.read(dst, cursor);
                if (read < 0) {
                    return null;
                }
                cursor += read;
            }
            byte[] sha1 = sha1(oggBytes);
            if (!index.waveSha1Matches(waveId, sha1)) {
                clearWaveBit(waveId);
                return null;
            }
            return OggVorbisDecoderSupport.decodeClientNative(oggBytes, closed::get);
        } catch (IOException | CancellationException ex) {
            return null;
        }
    }

    private boolean ensureWavePresent(int waveId) {
        if (isWaveAvailable(waveId)) {
            return true;
        }
        if (closed.get() || bankChannel == null || bankReadOnly || !fetchVanillaAudio) {
            return false;
        }
        CompletableFuture<Boolean> created = new CompletableFuture<>();
        CompletableFuture<Boolean> existing = inFlightFetches.putIfAbsent(waveId, created);
        if (existing != null) {
            try {
                return Boolean.TRUE.equals(existing.join());
            } catch (Throwable ignored) {
                return false;
            }
        }

        try {
            boolean ok = fetchAndWriteWave(waveId);
            created.complete(ok);
            return ok;
        } catch (Throwable ignored) {
            created.complete(false);
            return false;
        } finally {
            inFlightFetches.remove(waveId, created);
        }
    }

    private boolean fetchAndWriteWave(int waveId) {
        boolean acquired = false;
        try {
            fetchGate.acquire();
            acquired = true;
            if (closed.get()) {
                return false;
            }
            if (isWaveAvailable(waveId)) {
                return true;
            }

            String sha1Hex = index.waveSha1Hex(waveId);
            URI uri = URI.create(cdnBaseUrl + "/" + sha1Hex.substring(0, 2) + "/" + sha1Hex);
            HttpRequest request = HttpRequest.newBuilder(uri)
                    .timeout(fetchTimeout)
                    .GET()
                    .build();
            HttpResponse<byte[]> response = getHttpClient().send(request, HttpResponse.BodyHandlers.ofByteArray());
            if (closed.get() || response.statusCode() != 200) {
                return false;
            }
            byte[] payload = response.body();
            if (payload == null || payload.length != index.waveBankLength(waveId)) {
                return false;
            }
            byte[] digest = sha1(payload);
            if (!index.waveSha1Matches(waveId, digest)) {
                return false;
            }

            FileChannel ch = bankChannel;
            if (ch == null || !ch.isOpen() || closed.get()) {
                return false;
            }
            long off = index.waveBankOffset(waveId);
            ByteBuffer src = ByteBuffer.wrap(payload);
            synchronized (channelWriteLock) {
                if (closed.get() || !ch.isOpen()) {
                    return false;
                }
                long pos = off;
                while (src.hasRemaining()) {
                    pos += ch.write(src, pos);
                }
            }
            setWaveBit(waveId);
            try {
                persistBitsSidecar();
            } catch (IOException ex) {
                logger.log(Level.WARNING, "[Eidos] Failed to persist .eswb.bits sidecar after fetching wave " + waveId, ex);
            }
            return true;
        } catch (InterruptedException ie) {
            Thread.currentThread().interrupt();
            return false;
        } catch (Throwable ex) {
            return false;
        } finally {
            if (acquired) {
                fetchGate.release();
            }
        }
    }

    private HttpClient getHttpClient() {
        HttpClient client = this.httpClient;
        if (client == null) {
            synchronized (this) {
                client = this.httpClient;
                if (client == null) {
                    client = HttpClient.newBuilder()
                            .connectTimeout(fetchTimeout)
                            .followRedirects(HttpClient.Redirect.NORMAL)
                            .build();
                    this.httpClient = client;
                }
            }
        }
        return client;
    }

    private void runOnVirtual(Runnable task) {
        if (executor != null && !executor.isClosed()) {
            try {
                executor.execute(ExecutionMode.VIRTUAL, task);
                return;
            } catch (RuntimeException ignored) {
                // Fall back to owned virtual pool if engine rejected
            }
        }
        ExecutorService pool = ownedVirtualPool;
        if (pool == null) {
            synchronized (this) {
                pool = ownedVirtualPool;
                if (pool == null && !closed.get()) {
                    pool = Executors.newVirtualThreadPerTaskExecutor();
                    ownedVirtualPool = pool;
                }
            }
        }
        if (pool != null && !closed.get()) {
            pool.execute(task);
        }
    }

    private void initializeBankStorage(@Nullable InputStream bundledBankStream) throws IOException {
        assert bankPath != null && bitsPath != null;

        if (bundledBankStream != null) {
            extractBundledBank(bundledBankStream);
            this.bankChannel = FileChannel.open(bankPath, StandardOpenOption.READ);
            this.bankReadOnly = true;
            return;
        }

        if (Files.isRegularFile(bankPath) && isValidBankHeader(bankPath, index.waveCount(), index.totalBankBytes())) {
            loadBitsSidecar();
            this.bankChannel = fetchVanillaAudio
                    ? FileChannel.open(bankPath, StandardOpenOption.READ, StandardOpenOption.WRITE)
                    : FileChannel.open(bankPath, StandardOpenOption.READ);
            this.bankReadOnly = !fetchVanillaAudio;
            return;
        }

        if (!fetchVanillaAudio) {
            this.bankChannel = null;
            this.bankReadOnly = true;
            return;
        }

        preallocateSparseBank();
        persistBitsSidecar();
        this.bankChannel = FileChannel.open(bankPath, StandardOpenOption.READ, StandardOpenOption.WRITE);
        this.bankReadOnly = false;
    }

    private void extractBundledBank(InputStream bundledStream) throws IOException {
        assert bankPath != null;
        Path tmp = bankPath.resolveSibling(bankPath.getFileName().toString() + ".tmp");
        try (InputStream in = bundledStream) {
            Files.copy(in, tmp, StandardCopyOption.REPLACE_EXISTING);
        }
        if (!isValidBankHeader(tmp, index.waveCount(), index.totalBankBytes())) {
            Files.deleteIfExists(tmp);
            throw new IOException("Invalid bundled ESWB bank header or length");
        }
        atomicMove(tmp, bankPath);
        markAllWavesAvailable();
        persistBitsSidecar();
    }

    private void preallocateSparseBank() throws IOException {
        assert bankPath != null;
        Path tmp = bankPath.resolveSibling(bankPath.getFileName().toString() + ".tmp");
        Files.deleteIfExists(tmp);
        long totalBytes = index.totalBankBytes();
        try {
            FileChannel ch;
            try {
                ch = FileChannel.open(tmp,
                        StandardOpenOption.CREATE_NEW,
                        StandardOpenOption.WRITE,
                        StandardOpenOption.SPARSE);
            } catch (UnsupportedOperationException ignored) {
                ch = FileChannel.open(tmp,
                        StandardOpenOption.CREATE_NEW,
                        StandardOpenOption.WRITE);
            }
            try (FileChannel channel = ch) {
                ByteBuffer hdr = ByteBuffer.wrap(encodeEswbHeader(index.waveCount(), totalBytes));
                long pos = 0L;
                while (hdr.hasRemaining()) {
                    pos += channel.write(hdr, pos);
                }
                if (totalBytes > EsdxFormat.ESWB_HEADER_BYTES) {
                    ByteBuffer zero = ByteBuffer.wrap(new byte[]{0});
                    channel.write(zero, totalBytes - 1L);
                }
            }
        } catch (IOException ex) {
            Files.deleteIfExists(tmp);
            throw ex;
        }
        atomicMove(tmp, bankPath);
    }

    private static byte[] encodeEswbHeader(int waveCount, long totalBytes) {
        ByteBuffer buf = ByteBuffer.allocate(EsdxFormat.ESWB_HEADER_BYTES).order(ByteOrder.LITTLE_ENDIAN);
        buf.put(EsdxFormat.ESWB_MAGIC);
        buf.putInt(EsdxFormat.ESWB_VERSION);
        buf.putInt(waveCount);
        buf.putInt(0);
        buf.putLong(totalBytes);
        buf.putLong(0L);
        return buf.array();
    }

    private static boolean isValidBankHeader(Path path, int expectedWaveCount, long expectedTotalBytes) throws IOException {
        long size = Files.size(path);
        if (size < EsdxFormat.ESWB_HEADER_BYTES || size < expectedTotalBytes) {
            return false;
        }
        byte[] header = new byte[EsdxFormat.ESWB_HEADER_BYTES];
        try (FileChannel ch = FileChannel.open(path, StandardOpenOption.READ)) {
            ByteBuffer dst = ByteBuffer.wrap(header);
            while (dst.hasRemaining()) {
                if (ch.read(dst) < 0) {
                    return false;
                }
            }
        }
        for (int i = 0; i < 4; i++) {
            if (header[i] != EsdxFormat.ESWB_MAGIC[i]) {
                return false;
            }
        }
        ByteBuffer buf = ByteBuffer.wrap(header).order(ByteOrder.LITTLE_ENDIAN);
        buf.position(4);
        int version = buf.getInt();
        int waveCount = buf.getInt();
        buf.getInt(); // reserved flags
        long totalBytes = buf.getLong();
        return version == EsdxFormat.ESWB_VERSION
                && waveCount == expectedWaveCount
                && totalBytes == expectedTotalBytes;
    }

    private void markAllWavesAvailable() {
        int n = index.waveCount();
        for (int w = 0; w < n; w++) {
            setWaveBit(w);
        }
    }

    private void setWaveBit(int waveId) {
        int word = waveId >>> 6;
        long mask = 1L << (waveId & 63);
        while (true) {
            long cur = availabilityBits.get(word);
            if ((cur & mask) != 0L) {
                return;
            }
            if (availabilityBits.compareAndSet(word, cur, cur | mask)) {
                return;
            }
        }
    }

    private void clearWaveBit(int waveId) {
        int word = waveId >>> 6;
        long mask = ~(1L << (waveId & 63));
        while (true) {
            long cur = availabilityBits.get(word);
            long next = cur & mask;
            if (cur == next || availabilityBits.compareAndSet(word, cur, next)) {
                return;
            }
        }
    }

    private void loadBitsSidecar() {
        if (bitsPath == null || !Files.isRegularFile(bitsPath)) {
            return;
        }
        try {
            byte[] data = Files.readAllBytes(bitsPath);
            int words = availabilityBits.length();
            if (data.length < 8 + words * Long.BYTES) {
                return;
            }
            ByteBuffer buf = ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN);
            int magic = buf.getInt();
            int waveCount = buf.getInt();
            if (magic != BITS_MAGIC || waveCount != index.waveCount()) {
                return;
            }
            for (int i = 0; i < words; i++) {
                availabilityBits.set(i, buf.getLong());
            }
        } catch (IOException ignored) {
            // Treat unreadable sidecar as empty bitset
        }
    }

    private void persistBitsSidecar() throws IOException {
        if (bitsPath == null) {
            return;
        }
        synchronized (bitsWriteLock) {
            if (closed.get()) {
                return;
            }
            int words = availabilityBits.length();
            ByteBuffer buf = ByteBuffer.allocate(8 + words * Long.BYTES).order(ByteOrder.LITTLE_ENDIAN);
            buf.putInt(BITS_MAGIC);
            buf.putInt(index.waveCount());
            for (int i = 0; i < words; i++) {
                buf.putLong(availabilityBits.get(i));
            }
            Path tmp = bitsPath.resolveSibling(bitsPath.getFileName().toString() + ".tmp");
            try {
                Files.write(tmp, buf.array());
                atomicMove(tmp, bitsPath);
            } finally {
                Files.deleteIfExists(tmp);
            }
        }
    }

    private void cleanupStaleFiles(String currentPrefix) {
        if (cacheDir == null || !Files.isDirectory(cacheDir)) {
            return;
        }
        String mcPrefix = index.mcVersion() + "-";
        String keepBank = currentPrefix + ".eswb";
        String keepBits = currentPrefix + ".eswb.bits";
        try (Stream<Path> entries = Files.list(cacheDir)) {
            for (Path entry : entries.toList()) {
                if (!Files.isRegularFile(entry)) {
                    continue;
                }
                String name = entry.getFileName().toString();
                boolean isOwnTmp = name.startsWith(mcPrefix)
                        && (name.endsWith(".eswb.tmp") || name.endsWith(".eswb.bits.tmp"));
                boolean isStaleBank = name.startsWith(mcPrefix)
                        && (name.endsWith(".eswb") || name.endsWith(".eswb.bits"))
                        && !name.equals(keepBank)
                        && !name.equals(keepBits);
                if (isOwnTmp || isStaleBank) {
                    try {
                        Files.deleteIfExists(entry);
                    } catch (IOException ex) {
                        logger.log(Level.FINE, "[Eidos] Could not delete stale cache file " + entry, ex);
                    }
                }
            }
        } catch (IOException ignored) {
        }
    }

    private static void atomicMove(Path src, Path dst) throws IOException {
        try {
            Files.move(src, dst, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } catch (AtomicMoveNotSupportedException ignored) {
            Files.move(src, dst, StandardCopyOption.REPLACE_EXISTING);
        }
    }

    private static byte[] sha1(byte[] bytes) {
        try {
            return MessageDigest.getInstance("SHA-1").digest(bytes);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-1 unavailable", e);
        }
    }

    @Override
    public void close() {
        if (!closed.compareAndSet(false, true)) {
            return;
        }
        for (CompletableFuture<ClientDecodedWave> future : inFlightDecodes.values()) {
            future.cancel(true);
        }
        inFlightDecodes.clear();
        for (CompletableFuture<Boolean> future : inFlightFetches.values()) {
            future.cancel(true);
        }
        inFlightFetches.clear();

        synchronized (l1Lock) {
            l1Cache.clear();
            l1Bytes = 0L;
        }
        synchronized (l2Lock) {
            l2Cache.clear();
            l2Bytes = 0L;
        }

        FileChannel ch = this.bankChannel;
        this.bankChannel = null;
        if (ch != null) {
            try {
                ch.close();
            } catch (IOException ignored) {
            }
        }

        ExecutorService pool = this.ownedVirtualPool;
        this.ownedVirtualPool = null;
        if (pool != null) {
            pool.shutdownNow();
        }
        HttpClient client = this.httpClient;
        this.httpClient = null;
        if (client != null) {
            client.shutdownNow();
        }
    }
}
