package me.stella.eidos.effects.sfx.dictionary;

import com.sun.net.httpserver.HttpServer;
import me.stella.eidos.effects.sfx.SfxConfig;
import me.stella.eidos.effects.sfx.SfxId;
import me.stella.eidos.effects.sfx.codec.ClientDecodedWave;
import me.stella.eidos.effects.sfx.codec.PcmAudio;
import me.stella.eidos.effects.sfx.dsp.CompiledSfx;
import me.stella.eidos.platform.bridge.SoundAssetSource;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Verifies {@link EsdxWriter}/{@link EsdxReader} CRC32 and SoA round-tripping, {@link WaveBankStore}
 * {@code FileChannel} extraction/stale cleanup/Windows deletability after close, sparse CDN fetch with
 * SHA-1 verification and fail-soft fallback, and per-version {@link SoundAssetSource} isolation.
 */
class EsdxAndWaveBankTest {

    @TempDir
    Path tempDir;

    @Test
    void esdxWriterReaderRoundTripCrc32TamperAndDescriptorDeterminism() throws Exception {
        SyntheticDictionaryFixtures.WaveSpec tone440 =
                SyntheticDictionaryFixtures.waveFromResource("/sfx/tone_440.ogg", false);
        SyntheticDictionaryFixtures.WaveSpec kick =
                SyntheticDictionaryFixtures.waveFromResource("/sfx/synthetic/synth_kick.ogg", false);

        // Descriptor extraction must be bit-reproducible across calls
        WaveDescriptorExtractor.ExtractedDescriptor secondExtract =
                WaveDescriptorExtractor.extract(tone440.decoded());
        assertArrayEquals(tone440.descriptor().pitchInvariant32(), secondExtract.pitchInvariant32());
        assertArrayEquals(tone440.descriptor().spectrum64(), secondExtract.spectrum64());
        assertArrayEquals(tone440.descriptor().headEnv256(), secondExtract.headEnv256());
        assertArrayEquals(tone440.descriptor().fullEnv32(), secondExtract.fullEnv32());

        List<SyntheticDictionaryFixtures.EventSpec> events = List.of(
                new SyntheticDictionaryFixtures.EventSpec("eidos:tone", true, false, List.of(
                        new SyntheticDictionaryFixtures.LeafSpec(0, 0.75f, 1.25f, 24, 5, (byte) 0)
                )),
                new SyntheticDictionaryFixtures.EventSpec("minecraft:entity.creeper.primed", true, true, List.of(
                        new SyntheticDictionaryFixtures.LeafSpec(1, 1.0f, 1.0f, 16, 0, (byte) 0)
                ))
        );
        SyntheticDictionaryFixtures.DictionaryBundle bundle =
                SyntheticDictionaryFixtures.assemble("1.21.11", List.of(tone440, kick), events);

        Path esdxFile = tempDir.resolve("roundtrip.esdx");
        String writtenSha = EsdxWriter.write(bundle.index(), esdxFile);
        EsdxIndex readBack = EsdxReader.read(esdxFile);

        assertEquals(writtenSha, readBack.sha256());
        assertEquals("1.21.11", readBack.mcVersion());
        assertEquals(ClientSoundMirror.GainModel.CLAMP_THEN_CATEGORY, readBack.gainModel());
        assertEquals(2, readBack.eventCount());
        assertEquals(2, readBack.leafCount());
        assertEquals(2, readBack.waveCount());

        int toneEv = readBack.findEvent("eidos:tone");
        assertEquals(0, toneEv);
        assertTrue(readBack.eventHasSubtitle(toneEv));
        assertFalse(readBack.eventDeniedGameplay(toneEv));
        assertEquals(-1, readBack.findEvent("eidos:absent"));

        int creeperEv = readBack.findEvent("minecraft:entity.creeper.primed");
        assertEquals(1, creeperEv);
        assertTrue(readBack.eventDeniedGameplay(creeperEv));

        assertEquals(0.75f, readBack.leafVolumeMultiplier(0), 1e-6f);
        assertEquals(1.25f, readBack.leafPitchMultiplier(0), 1e-6f);
        assertEquals(24, readBack.leafAttenuationDistance(0));
        assertEquals(ClientSoundMirror.seedForAttempt(5), readBack.leafSeed(0));
        assertArrayEquals(tone440.sha1(), readBack.waveSha1Copy(0));
        assertArrayEquals(tone440.descriptor().spectrum64(),
                Arrays.copyOfRange(readBack.descSpectrum64Array(), readBack.spectrumOffset(0),
                        readBack.spectrumOffset(0) + EsdxFormat.SPECTRUM_BINS));

        // Flip a payload byte near the end (DESC section) and verify CRC32 validation rejects it
        byte[] tampered = Files.readAllBytes(esdxFile);
        tampered[tampered.length - 17] ^= (byte) 0x5A;
        IOException crcEx = assertThrows(IOException.class, () -> EsdxReader.decode(tampered));
        assertTrue(crcEx.getMessage().contains("CRC32"), "Expected CRC32 error, got: " + crcEx.getMessage());
    }

    @Test
    void bundledBankExtractionStaleCleanupAndWindowsDeletableAfterShutdown() throws Exception {
        SyntheticDictionaryFixtures.WaveSpec tone440 =
                SyntheticDictionaryFixtures.waveFromResource("/sfx/tone_440.ogg", false);
        SyntheticDictionaryFixtures.DictionaryBundle bundle = SyntheticDictionaryFixtures.assemble(
                "1.21.4",
                List.of(tone440),
                List.of(new SyntheticDictionaryFixtures.EventSpec("eidos:tone", false, false,
                        List.of(new SyntheticDictionaryFixtures.LeafSpec(0, 1.0f, 1.0f, 16, 0, (byte) 0))))
        );

        Path cacheDir = tempDir.resolve("cache");
        Files.createDirectories(cacheDir);
        Path staleSameMc = cacheDir.resolve("1.21.4-0000000000000000.eswb");
        Path staleSameBits = cacheDir.resolve("1.21.4-0000000000000000.eswb.bits");
        Path staleTmp = cacheDir.resolve("1.21.4-partial.eswb.tmp");
        Path unrelatedTmp = cacheDir.resolve("unrelated.tmp");
        Path otherMc = cacheDir.resolve("1.21.11-keepme.eswb");
        Files.writeString(staleSameMc, "stale");
        Files.writeString(staleSameBits, "stale-bits");
        Files.writeString(staleTmp, "tmp");
        Files.writeString(unrelatedTmp, "keep-tmp");
        Files.writeString(otherMc, "other-version");

        AtomicLong clock = new AtomicLong(10_000L);
        WaveBankStore store = new WaveBankStore(
                bundle.index(),
                cacheDir,
                new ByteArrayInputStream(bundle.eswbBytes()),
                false,
                WaveBankStore.FetchMode.LAZY,
                WaveBankStore.DEFAULT_CDN_BASE_URL,
                WaveBankStore.DEFAULT_L1_BYTES,
                WaveBankStore.DEFAULT_L2_BYTES,
                60_000L,
                null,
                clock::get,
                Logger.getLogger("EsdxBankTest")
        );

        assertFalse(Files.exists(staleSameMc), "Stale same-version .eswb must be deleted");
        assertFalse(Files.exists(staleSameBits), "Stale same-version .eswb.bits must be deleted");
        assertFalse(Files.exists(staleTmp), "Leftover same-version *.eswb.tmp must be deleted");
        assertTrue(Files.exists(unrelatedTmp), "Unrelated *.tmp must not be touched");
        assertTrue(Files.exists(otherMc), "Other-version .eswb should not be touched");

        Path bankPath = store.bankPath();
        Path bitsPath = store.bitsPath();
        assertNotNull(bankPath);
        assertNotNull(bitsPath);
        assertTrue(Files.isRegularFile(bankPath));
        assertTrue(Files.isRegularFile(bitsPath));
        assertTrue(store.isBankComplete());

        // Populate L1 and L2 caches
        ClientDecodedWave wave = store.getOrDecodeWave(0, () -> false);
        assertNotNull(wave);
        assertEquals(tone440.decoded().frameCount(), wave.frameCount());
        assertTrue(store.l1CacheBytes() > 0L);

        store.putPitchedAtom(new WaveBankStore.PitchedAtom(0, 0, 1.0f, 4, new float[4 * EsdxFormat.SPECTRUM_BINS], 1.0f));
        assertTrue(store.l2CacheBytes() > 0L);

        // Idle eviction clears L1/L2 once idleEvictMillis elapses
        clock.addAndGet(61_000L);
        store.evictIfIdle(clock.get());
        assertEquals(0L, store.l1CacheBytes());
        assertEquals(0L, store.l2CacheBytes());

        // Re-populate L1/L2 then verify shutdown/close releases caches and Windows file handles immediately
        assertNotNull(store.getOrDecodeWave(0, () -> false));
        store.putPitchedAtom(new WaveBankStore.PitchedAtom(0, 4, 1.1f, 4, new float[4 * EsdxFormat.SPECTRUM_BINS], 1.0f));
        assertTrue(store.l1CacheBytes() > 0L);
        assertTrue(store.l2CacheBytes() > 0L);

        store.close();
        assertTrue(store.isClosed());
        assertEquals(0L, store.l1CacheBytes());
        assertEquals(0L, store.l2CacheBytes());
        assertDoesNotThrow(() -> Files.delete(bankPath), "Bank file must be deletable on Windows after close()");
        assertDoesNotThrow(() -> Files.delete(bitsPath), "Bits sidecar must be deletable after close()");
    }

    @Test
    void lazySparseCdnFetchVerifiesSha1PersistsBitsetAndFailsSoftOnErrors() throws Exception {
        SyntheticDictionaryFixtures.WaveSpec wave0 =
                SyntheticDictionaryFixtures.waveFromResource("/sfx/tone_440.ogg", false);
        SyntheticDictionaryFixtures.WaveSpec wave1 =
                SyntheticDictionaryFixtures.waveFromResource("/sfx/synthetic/synth_kick.ogg", false);
        SyntheticDictionaryFixtures.WaveSpec wave2 =
                SyntheticDictionaryFixtures.waveFromResource("/sfx/synthetic/synth_snare.ogg", false);
        SyntheticDictionaryFixtures.WaveSpec wave3 =
                SyntheticDictionaryFixtures.waveFromResource("/sfx/synthetic/synth_hat.ogg", false);

        List<SyntheticDictionaryFixtures.WaveSpec> waves = List.of(wave0, wave1, wave2, wave3);
        List<SyntheticDictionaryFixtures.EventSpec> events = List.of(
                new SyntheticDictionaryFixtures.EventSpec("eidos:tone", false, false,
                        List.of(new SyntheticDictionaryFixtures.LeafSpec(0, 1.0f, 1.0f, 16, 0, (byte) 0))),
                new SyntheticDictionaryFixtures.EventSpec("eidos:kick", false, false,
                        List.of(new SyntheticDictionaryFixtures.LeafSpec(1, 1.0f, 1.0f, 16, 0, (byte) 0))),
                new SyntheticDictionaryFixtures.EventSpec("eidos:snare", false, false,
                        List.of(new SyntheticDictionaryFixtures.LeafSpec(2, 1.0f, 1.0f, 16, 0, (byte) 0))),
                new SyntheticDictionaryFixtures.EventSpec("eidos:hat", false, false,
                        List.of(new SyntheticDictionaryFixtures.LeafSpec(3, 1.0f, 1.0f, 16, 0, (byte) 0)))
        );
        SyntheticDictionaryFixtures.DictionaryBundle bundle =
                SyntheticDictionaryFixtures.assemble("1.21.11", waves, events);

        String sha0 = SyntheticDictionaryFixtures.hex(wave0.sha1());
        String sha1 = SyntheticDictionaryFixtures.hex(wave1.sha1());
        String sha2 = SyntheticDictionaryFixtures.hex(wave2.sha1());
        String sha3 = SyntheticDictionaryFixtures.hex(wave3.sha1());

        List<String> requestedPaths = Collections.synchronizedList(new ArrayList<>());
        Map<String, Integer> pathHits = new ConcurrentHashMap<>();

        HttpServer server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        server.createContext("/", exchange -> {
            String path = exchange.getRequestURI().getPath();
            requestedPaths.add(path);
            pathHits.merge(path, 1, Integer::sum);

            if (path.endsWith("/" + sha0)) {
                byte[] body = wave0.oggBytes();
                exchange.sendResponseHeaders(200, body.length);
                try (OutputStream os = exchange.getResponseBody()) {
                    os.write(body);
                }
            } else if (path.endsWith("/" + sha1)) {
                // Corrupt SHA-1 payload of exact expected length -> must be rejected!
                byte[] corrupt = wave1.oggBytes().clone();
                corrupt[corrupt.length / 2] ^= (byte) 0xFF;
                exchange.sendResponseHeaders(200, corrupt.length);
                try (OutputStream os = exchange.getResponseBody()) {
                    os.write(corrupt);
                }
            } else if (path.endsWith("/" + sha2)) {
                // HTTP 500 -> fail soft
                exchange.sendResponseHeaders(500, -1);
                exchange.close();
            } else if (path.endsWith("/" + sha3)) {
                // Slow timeout -> fail soft
                try {
                    Thread.sleep(900L);
                } catch (InterruptedException ignored) {
                }
                byte[] body = wave3.oggBytes();
                exchange.sendResponseHeaders(200, body.length);
                try (OutputStream os = exchange.getResponseBody()) {
                    os.write(body);
                }
            } else {
                exchange.sendResponseHeaders(404, -1);
                exchange.close();
            }
        });
        server.start();

        Path cacheDir = tempDir.resolve("sparse-cdn");
        String cdnBase = "http://127.0.0.1:" + server.getAddress().getPort();
        AtomicLong clock = new AtomicLong(50_000L);

        try {
            try (WaveBankStore store = new WaveBankStore(
                    bundle.index(),
                    cacheDir,
                    null,
                    true,
                    WaveBankStore.FetchMode.LAZY,
                    cdnBase,
                    Duration.ofMillis(350),
                    WaveBankStore.DEFAULT_L1_BYTES,
                    WaveBankStore.DEFAULT_L2_BYTES,
                    60_000L,
                    null,
                    clock::get,
                    Logger.getLogger("LazyCdnTest")
            )) {
                assertFalse(store.isWaveAvailable(0));
                assertFalse(store.isWaveAvailable(1));
                assertEquals("audio", store.audioState(), "Every wave can still be fetched");

                // Fetch ONLY wave 0 lazily
                ClientDecodedWave decoded0 = store.getOrDecodeWave(0, () -> false);
                assertNotNull(decoded0);
                assertTrue(store.isWaveAvailable(0));
                assertFalse(store.isWaveAvailable(1));
                assertFalse(store.isWaveAvailable(2));
                assertFalse(store.isWaveAvailable(3));
                assertEquals(List.of("/" + sha0.substring(0, 2) + "/" + sha0), requestedPaths);
                assertEquals(0L, store.missedFetches());

                // Corrupt SHA-1 for wave 1 must be rejected and NOT set availability bit
                assertNull(store.getOrDecodeWave(1, () -> false));
                assertFalse(store.isWaveAvailable(1));

                // HTTP 500 for wave 2 and timeout for wave 3 fail soft to null without throwing
                assertNull(store.getOrDecodeWave(2, () -> false));
                assertFalse(store.isWaveAvailable(2));
                assertNull(store.getOrDecodeWave(3, () -> false));
                assertFalse(store.isWaveAvailable(3));
                assertEquals(3L, store.missedFetches());
            }

            // Reopen from same cacheDir: persisted .eswb.bits must mark wave 0 available with ZERO new HTTP hits
            int hitsBeforeReopen = requestedPaths.size();
            try (WaveBankStore reopened = new WaveBankStore(
                    bundle.index(),
                    cacheDir,
                    null,
                    true,
                    WaveBankStore.FetchMode.LAZY,
                    cdnBase,
                    Duration.ofMillis(350),
                    WaveBankStore.DEFAULT_L1_BYTES,
                    WaveBankStore.DEFAULT_L2_BYTES,
                    60_000L,
                    null,
                    clock::get,
                    Logger.getLogger("LazyCdnTest")
            )) {
                assertTrue(reopened.isWaveAvailable(0), "Persisted .eswb.bits sidecar should retain wave 0");
                assertFalse(reopened.isWaveAvailable(1));
                ClientDecodedWave cachedWave0 = reopened.getOrDecodeWave(0, () -> false);
                assertNotNull(cachedWave0);
                assertEquals(hitsBeforeReopen, requestedPaths.size(), "Wave 0 should read locally without HTTP");

                // End-to-end compile against partial/failing-soft WaveBankStore must still succeed via descriptor fallback
                int sr = 24_000;
                float[] snareProbe = new float[sr / 4];
                for (int i = 0; i < snareProbe.length; i++) {
                    double t = (double) i / sr;
                    snareProbe[i] = (float) (0.7d * Math.sin(2.0d * Math.PI * 190.0d * t) * Math.exp(-t / 0.05d));
                }
                SfxConfig cfg = SfxConfig.builder().fetchVanillaAudio(true).dictionaryCdnBaseUrl(cdnBase).build();
                CompiledSfx compiled = DictionarySfxCompiler.compile(
                        SfxId.shared("soft_fallback"), new PcmAudio(snareProbe, sr), "sha-soft", cfg,
                        bundle.index(), reopened, () -> false);
                assertFalse(compiled.bankComplete());
                assertTrue(compiled.isDictionaryBacked());
                assertTrue(compiled.voiceCount() >= 1);
            }
        } finally {
            server.stop(0);
        }
    }

    @Test
    void versionIsolationContractsSeparate2104And2111AssetSources() throws Exception {
        assertFalse(SoundAssetSource.NONE.isAvailable());
        assertEquals("none", SoundAssetSource.NONE.mcVersion());
        assertNull(SoundAssetSource.NONE.openIndex());
        assertNull(SoundAssetSource.NONE.openBundledBank());

        // Verify classpath factory binds strictly to the anchor package
        SoundAssetSource syntheticSource = SoundAssetSource.classpath(
                EsdxAndWaveBankTest.class, "1.21.11", "absent.esdx", "absent.eswb");
        assertEquals("1.21.11", syntheticSource.mcVersion());
        assertFalse(syntheticSource.isAvailable());

        // Verify PaperBridge2104 and PaperBridge2111 source files isolate their own version paths
        Path root = Path.of("nms");
        if (!Files.isDirectory(root)) {
            root = Path.of("../nms");
        }
        String bridge2104 = Files.readString(root.resolve("v1_21_4/src/main/java/me/stella/eidos/nms/v1_21_4/PaperBridge2104.java"), StandardCharsets.UTF_8);
        String bridge2111 = Files.readString(root.resolve("v1_21_11/src/main/java/me/stella/eidos/nms/v1_21_11/PaperBridge2111.java"), StandardCharsets.UTF_8);

        assertTrue(bridge2104.contains("PaperBridge2104.class, \"1.21.4\", \"sfx/vanilla.esdx\", \"sfx/vanilla.eswb\""),
                "PaperBridge2104 must bind only v1_21_4 sfx resources");
        assertFalse(bridge2104.contains("1.21.11") || bridge2104.contains("v1_21_11"),
                "PaperBridge2104 must not reference 1.21.11");

        assertTrue(bridge2111.contains("PaperBridge2111.class, \"1.21.11\", \"sfx/vanilla.esdx\", \"sfx/vanilla.eswb\""),
                "PaperBridge2111 must bind only v1_21_11 sfx resources");
        assertFalse(bridge2111.contains("1.21.4") || bridge2111.contains("v1_21_4"),
                "PaperBridge2111 must not reference 1.21.4");
    }
}
