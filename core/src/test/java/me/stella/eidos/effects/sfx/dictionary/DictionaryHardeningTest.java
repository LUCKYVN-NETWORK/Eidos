package me.stella.eidos.effects.sfx.dictionary;

import me.stella.eidos.effects.sfx.SfxConfig;
import me.stella.eidos.effects.sfx.SfxId;
import me.stella.eidos.effects.sfx.codec.PcmAudio;
import me.stella.eidos.effects.sfx.dsp.CompiledSfx;
import me.stella.eidos.platform.bridge.SoundAssetSource;
import org.jetbrains.annotations.Nullable;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.logging.Logger;
import java.util.zip.CRC32;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Hardening tests for {@link EsdxReader} validation, {@link WaveBankStore} header/sparse/cleanup safety,
 * {@link VanillaSoundDictionary} close races and MC version checks, and {@link ClientSoundMirror} polyphase cache determinism.
 */
class DictionaryHardeningTest {

    @TempDir
    Path tempDir;

    @Test
    void esdxReaderRejectsAnalyzerVersionMismatchDuplicateTagsOverlappingRangesAndInvalidBounds() throws Exception {
        SyntheticDictionaryFixtures.DictionaryBundle bundle =
                SyntheticDictionaryFixtures.buildRichSyntheticDictionary("1.21.11");
        byte[] valid = bundle.esdxBytes();

        // 1. analyzerVersion mismatch at header offset 8
        byte[] badAnalyzer = valid.clone();
        ByteBuffer.wrap(badAnalyzer).order(ByteOrder.LITTLE_ENDIAN).putInt(8, EsdxFormat.ANALYZER_VERSION + 99);
        IOException avEx = assertThrows(IOException.class, () -> EsdxReader.decode(badAnalyzer));
        assertTrue(avEx.getMessage().contains("analyzerVersion"), "Unexpected message: " + avEx.getMessage());

        // Locate section directory offset after header strings
        int dirOffset = locateSectionDirectoryOffset(valid);

        // 2. Duplicate section tag: overwrite section 1's tag with section 0's tag
        byte[] dupTag = valid.clone();
        ByteBuffer dupBuf = ByteBuffer.wrap(dupTag).order(ByteOrder.LITTLE_ENDIAN);
        int tag0 = dupBuf.getInt(dirOffset);
        dupBuf.putInt(dirOffset + 20, tag0);
        IOException dupEx = assertThrows(IOException.class, () -> EsdxReader.decode(dupTag));
        assertTrue(dupEx.getMessage().contains("Duplicate"), "Unexpected message: " + dupEx.getMessage());

        // 3. Overlapping section byte range: point section 1 to section 0's offset/length/crc
        byte[] overlap = valid.clone();
        ByteBuffer ovBuf = ByteBuffer.wrap(overlap).order(ByteOrder.LITTLE_ENDIAN);
        long off0 = ovBuf.getLong(dirOffset + 4);
        int len0 = ovBuf.getInt(dirOffset + 12);
        int crc0 = ovBuf.getInt(dirOffset + 16);
        ovBuf.putLong(dirOffset + 20 + 4, off0);
        ovBuf.putInt(dirOffset + 20 + 12, len0);
        ovBuf.putInt(dirOffset + 20 + 16, crc0);
        IOException ovEx = assertThrows(IOException.class, () -> EsdxReader.decode(overlap));
        assertTrue(ovEx.getMessage().contains("Overlapping"), "Unexpected message: " + ovEx.getMessage());

        // 4. Out-of-bounds leafWaveId (recompute LEAF CRC so referential check catches it!)
        byte[] badWaveRef = valid.clone();
        ByteBuffer bwBuf = ByteBuffer.wrap(badWaveRef).order(ByteOrder.LITTLE_ENDIAN);
        long leafOff = bwBuf.getLong(dirOffset + 2 * 20 + 4);
        int leafLen = bwBuf.getInt(dirOffset + 2 * 20 + 12);
        int leafCount = bwBuf.getInt((int) leafOff);
        // leafWaveId[0] starts after count (4) + leafEventId (leafCount * 4)
        bwBuf.putInt((int) leafOff + 4 + leafCount * 4, 9999);
        updateSectionCrc(badWaveRef, dirOffset + 2 * 20, (int) leafOff, leafLen);
        IOException refEx = assertThrows(IOException.class, () -> EsdxReader.decode(badWaveRef));
        assertTrue(refEx.getMessage().contains("waveId"), "Unexpected message: " + refEx.getMessage());

        // 5. Invalid event leaf bounds (eventFirstLeaf + eventLeafCount > leafCount)
        byte[] badEvBounds = valid.clone();
        ByteBuffer evBuf = ByteBuffer.wrap(badEvBounds).order(ByteOrder.LITTLE_ENDIAN);
        long evntOff = evBuf.getLong(dirOffset + 20 + 4);
        int evntLen = evBuf.getInt(dirOffset + 20 + 12);
        // eventFirstLeaf[0] sits right after evCount (4 bytes)
        evBuf.putInt((int) evntOff + 4, leafCount + 5);
        updateSectionCrc(badEvBounds, dirOffset + 20, (int) evntOff, evntLen);
        IOException evEx = assertThrows(IOException.class, () -> EsdxReader.decode(badEvBounds));
        assertTrue(evEx.getMessage().contains("leaf range"), "Unexpected message: " + evEx.getMessage());
    }

    @Test
    void waveBankStoreValidatesHeaderFieldsPreallocatesSparseAndScopesTmpCleanup() throws Exception {
        SyntheticDictionaryFixtures.WaveSpec tone =
                SyntheticDictionaryFixtures.waveFromResource("/sfx/synthetic/synth_harp_440.ogg", false);
        SyntheticDictionaryFixtures.DictionaryBundle bundle = SyntheticDictionaryFixtures.assemble(
                "1.21.11",
                List.of(tone),
                List.of(new SyntheticDictionaryFixtures.EventSpec("eidos:harp", false, false,
                        List.of(new SyntheticDictionaryFixtures.LeafSpec(0, 1.0f, 1.0f, 16, 0, (byte) 0))))
        );
        EsdxIndex index = bundle.index();
        AtomicLong clock = new AtomicLong(1_000L);

        // 1. Scoped .tmp cleanup: unrelated custom.tmp must survive while own stale .eswb.tmp is cleaned
        Path cacheDir = tempDir.resolve("scoped-cache");
        Files.createDirectories(cacheDir);
        Path unrelatedTmp = cacheDir.resolve("unrelated-plugin.tmp");
        Path ownStaleTmp = cacheDir.resolve("1.21.11-oldprefix.eswb.tmp");
        Path ownStaleBitsTmp = cacheDir.resolve("1.21.11-oldprefix.eswb.bits.tmp");
        Files.writeString(unrelatedTmp, "keep-me");
        Files.writeString(ownStaleTmp, "delete-me");
        Files.writeString(ownStaleBitsTmp, "delete-me-bits");

        // 2. Sparse preallocation with fetchVanillaAudio=true creates valid header + exact totalBankBytes
        try (WaveBankStore sparse = new WaveBankStore(
                index, cacheDir, null, true, WaveBankStore.FetchMode.LAZY,
                WaveBankStore.DEFAULT_CDN_BASE_URL, WaveBankStore.DEFAULT_L1_BYTES, WaveBankStore.DEFAULT_L2_BYTES,
                60_000L, null, clock::get, Logger.getLogger("HardeningSparse"))) {
            assertTrue(Files.isRegularFile(unrelatedTmp), "Unrelated .tmp file must NOT be deleted");
            assertFalse(Files.exists(ownStaleTmp), "Stale own .eswb.tmp must be deleted");
            assertFalse(Files.exists(ownStaleBitsTmp), "Stale own .eswb.bits.tmp must be deleted");
            assertNotNull(sparse.bankPath());
            assertEquals(index.totalBankBytes(), Files.size(sparse.bankPath()));
        }

        // 3. Corrupt waveCount in bundled .eswb header -> rejected by WaveBankStore
        byte[] badWaveCountEswb = bundle.eswbBytes().clone();
        ByteBuffer.wrap(badWaveCountEswb).order(ByteOrder.LITTLE_ENDIAN).putInt(8, index.waveCount() + 5);
        assertThrows(IOException.class, () -> {
            try (WaveBankStore ignored = new WaveBankStore(
                    index, tempDir.resolve("bad-wc"), new ByteArrayInputStream(badWaveCountEswb),
                    false, WaveBankStore.FetchMode.LAZY, WaveBankStore.DEFAULT_CDN_BASE_URL,
                    WaveBankStore.DEFAULT_L1_BYTES, WaveBankStore.DEFAULT_L2_BYTES,
                    60_000L, null, clock::get, Logger.getLogger("BadWc"))) {
                fail("Should have rejected mismatched header waveCount");
            }
        });

        // 4. Corrupt totalBytes in bundled .eswb header -> rejected by WaveBankStore
        byte[] badTotalBytesEswb = bundle.eswbBytes().clone();
        ByteBuffer.wrap(badTotalBytesEswb).order(ByteOrder.LITTLE_ENDIAN).putLong(16, index.totalBankBytes() + 123L);
        assertThrows(IOException.class, () -> {
            try (WaveBankStore ignored = new WaveBankStore(
                    index, tempDir.resolve("bad-tb"), new ByteArrayInputStream(badTotalBytesEswb),
                    false, WaveBankStore.FetchMode.LAZY, WaveBankStore.DEFAULT_CDN_BASE_URL,
                    WaveBankStore.DEFAULT_L1_BYTES, WaveBankStore.DEFAULT_L2_BYTES,
                    60_000L, null, clock::get, Logger.getLogger("BadTb"))) {
                fail("Should have rejected mismatched header totalBytes");
            }
        });
    }

    @Test
    void vanillaSoundDictionaryEnforcesMcVersionMatchClosesBankStreamOnFailureAndIsCloseRaceSafe() throws Exception {
        SyntheticDictionaryFixtures.DictionaryBundle bundle =
                SyntheticDictionaryFixtures.buildRichSyntheticDictionary("1.21.11");
        AtomicLong clock = new AtomicLong(1_000L);
        SfxConfig cfg = SfxConfig.defaults();

        // 1. MC version mismatch -> falls back cleanly to basic Fourier palette
        SoundAssetSource mismatchedSource = new SoundAssetSource() {
            @Override
            public String mcVersion() {
                return "1.21.11";
            }

            @Override
            public boolean isAvailable() {
                return true;
            }

            @Override
            public @Nullable InputStream openIndex() {
                return new ByteArrayInputStream(bundle.esdxBytes());
            }

            @Override
            public @Nullable InputStream openBundledBank() {
                return new ByteArrayInputStream(bundle.eswbBytes());
            }
        };
        try (VanillaSoundDictionary mismatchDict = new VanillaSoundDictionary(
                mismatchedSource, tempDir.resolve("ver-mismatch"), cfg, null,
                clock::get, Logger.getLogger("MismatchTest"), "1.21.4")) {
            assertFalse(mismatchDict.ensureInitialized(), "Version mismatch must reject dictionary");
            assertNull(mismatchDict.index());
            assertNull(mismatchDict.bankStore());

            float[] tone = new float[6000];
            for (int i = 0; i < tone.length; i++) {
                tone[i] = (float) (0.7d * Math.sin(2.0d * Math.PI * 440.0d * i / 24_000.0d));
            }
            CompiledSfx fallback = DictionarySfxCompiler.compile(
                    SfxId.shared("ver_fb"), new PcmAudio(tone, 24_000), "sha-fb", cfg, mismatchDict, () -> false);
            assertFalse(fallback.isDictionaryBacked());
            assertTrue(fallback.voiceCount() >= 1);
        }

        // 2. Bank stream closed even when WaveBankStore construction fails
        AtomicBoolean streamClosed = new AtomicBoolean(false);
        SoundAssetSource badBankSource = new SoundAssetSource() {
            @Override
            public String mcVersion() {
                return "1.21.11";
            }

            @Override
            public boolean isAvailable() {
                return true;
            }

            @Override
            public @Nullable InputStream openIndex() {
                return new ByteArrayInputStream(bundle.esdxBytes());
            }

            @Override
            public @Nullable InputStream openBundledBank() {
                return new ByteArrayInputStream(new byte[]{0, 1, 2, 3}) {
                    @Override
                    public void close() throws IOException {
                        streamClosed.set(true);
                        super.close();
                    }
                };
            }
        };
        try (VanillaSoundDictionary badBankDict = new VanillaSoundDictionary(
                badBankSource, tempDir.resolve("bad-bank-stream"), cfg, null,
                clock::get, Logger.getLogger("StreamLeakTest"), "1.21.11")) {
            assertFalse(badBankDict.ensureInitialized());
            assertTrue(streamClosed.get(), "Bundled bank stream must be closed on WaveBankStore failure");
        }

        // 3. Concurrent ensureInitialized() vs close() race must never leave a live store published
        ExecutorService pool = Executors.newFixedThreadPool(4);
        try {
            for (int iter = 0; iter < 25; iter++) {
                Path dir = tempDir.resolve("race-" + iter);
                VanillaSoundDictionary dict = new VanillaSoundDictionary(
                        mismatchedSource, dir, cfg, null, clock::get, Logger.getLogger("RaceDict"), "1.21.11");
                CountDownLatch start = new CountDownLatch(1);
                Future<?> fInit = pool.submit(() -> {
                    awaitQuietly(start);
                    dict.ensureInitialized();
                });
                Future<?> fClose = pool.submit(() -> {
                    awaitQuietly(start);
                    dict.close();
                });
                start.countDown();
                fInit.get(5, TimeUnit.SECONDS);
                fClose.get(5, TimeUnit.SECONDS);
                assertNull(dict.bankStore(), "Live WaveBankStore leaked after close() on iter " + iter);
                assertNull(dict.index(), "EsdxIndex leaked after close() on iter " + iter);
            }
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    void clientSoundMirrorPolyphaseCacheProducesBitIdenticalResamples() {
        float[] src = new float[2400];
        for (int i = 0; i < src.length; i++) {
            src[i] = (float) (0.7d * Math.sin(2.0d * Math.PI * 660.0d * i / 44_100.0d));
        }
        float[] first = ClientSoundMirror.resample(src, 44_100, 1.37f, 24_000, ClientSoundMirror.ResampleMode.KAISER_SINC);
        float[] second = ClientSoundMirror.resample(src, 44_100, 1.37f, 24_000, ClientSoundMirror.ResampleMode.KAISER_SINC);
        assertEquals(first.length, second.length);
        for (int i = 0; i < first.length; i++) {
            assertEquals(Float.floatToRawIntBits(first[i]), Float.floatToRawIntBits(second[i]),
                    "Polyphase cache mismatch at sample " + i);
        }
    }

    private static int locateSectionDirectoryOffset(byte[] bytes) {
        ByteBuffer buf = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN);
        buf.position(16); // magic(4) + formatVersion(4) + analyzerVersion(4) + gain(1) + pad(3)
        for (int s = 0; s < 3; s++) {
            int len = Short.toUnsignedInt(buf.getShort());
            buf.position(buf.position() + len);
        }
        buf.getInt(); // sectionCount
        return buf.position();
    }

    private static void updateSectionCrc(byte[] bytes, int dirEntryOffset, int secOffset, int secLen) {
        CRC32 crc = new CRC32();
        crc.update(bytes, secOffset, secLen);
        ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).putInt(dirEntryOffset + 16, (int) crc.getValue());
    }

    private static void awaitQuietly(CountDownLatch latch) {
        try {
            latch.await();
        } catch (InterruptedException ignored) {
            Thread.currentThread().interrupt();
        }
    }
}
