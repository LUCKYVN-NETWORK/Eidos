package me.stella.eidos.effects.sfx;

import me.stella.eidos.effects.sfx.dsp.CompiledSfx;
import me.stella.eidos.effects.sfx.dsp.SfxInstrumentPalette;
import me.stella.eidos.effects.sfx.runtime.CompiledSfxCache;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.util.List;
import java.util.logging.Logger;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.*;

class CompiledSfxCacheTest {

    @TempDir
    Path tempDir;

    private final Logger logger = Logger.getLogger("CompiledSfxCacheTest");
    private final SfxInstrumentPalette palette = SfxInstrumentPalette.vanillaHybrid();

    private CompiledSfx sampleDictionaryCompiled(SfxId id, int ticks, int voicesPerTick, boolean bankComplete) {
        int total = ticks * voicesPerTick;
        int[] tickOffsets = new int[ticks + 1];
        byte[] inst = new byte[total];
        int[] variantIds = new int[total];
        String[] keys = new String[total];
        int[] att = new int[total];
        int[] durs = new int[total];
        float[] spm = new float[total];
        float[] svm = new float[total];
        float[] freqs = new float[total];
        float[] pitches = new float[total];
        float[] vols = new float[total];
        byte[] sal = new byte[total];
        float[] bright = new float[total];
        long[] seeds = new long[total];

        String[] pool = {
                "minecraft:block.note_block.harp",
                "minecraft:block.note_block.bell",
                "minecraft:block.note_block.pling"
        };
        int idx = 0;
        for (int t = 0; t < ticks; t++) {
            tickOffsets[t] = idx;
            for (int v = 0; v < voicesPerTick; v++) {
                inst[idx] = (byte) (v % palette.size());
                variantIds[idx] = 100 + v * 7;
                keys[idx] = pool[v % pool.length];
                att[idx] = 16 + (v % 3) * 8;
                durs[idx] = 450 + t * 10;
                spm[idx] = 1.0f;
                svm[idx] = 0.85f;
                freqs[idx] = 440.0f + v * 55.0f;
                pitches[idx] = 0.75f + (v % 5) * 0.2f;
                vols[idx] = 0.9f - (v % 4) * 0.1f;
                sal[idx] = (byte) (120 + (v % 60));
                bright[idx] = 0.42f;
                seeds[idx] = 1_000_000L + idx * 17L;
                idx++;
            }
        }
        tickOffsets[ticks] = total;

        return new CompiledSfx(
                id,
                ticks * 50L,
                ticks,
                -12.5f,
                "abc123source",
                CompiledSfx.ANALYZER_VERSION,
                42L,
                palette,
                "dictsha999",
                bankComplete,
                tickOffsets,
                inst,
                variantIds,
                keys,
                att,
                durs,
                spm,
                svm,
                freqs,
                pitches,
                vols,
                sal,
                bright,
                seeds
        );
    }

    @Test
    void roundTripIsLosslessAndRebindsToRequestedSfxId() {
        CompiledSfxCache cache = new CompiledSfxCache(tempDir.resolve("c"), true, 64, 1024 * 1024, logger);
        CompiledSfx original = sampleDictionaryCompiled(SfxId.shared("laser"), 16, 4, true);
        String key = CompiledSfxCache.computeKey(original.sourceSha256(), original.optionsHash(),
                original.dictionarySha256(), original.bankComplete());

        assertNull(cache.get(key, SfxId.of("otherplugin", "beam"), palette));
        assertEquals(1, cache.misses());

        cache.put(key, original);
        assertEquals(1, cache.writes());

        CompiledSfx hydrated = cache.get(key, SfxId.of("otherplugin", "beam"), palette);
        assertNotNull(hydrated);
        assertEquals(1, cache.hits());
        assertEquals(SfxId.of("otherplugin", "beam"), hydrated.id());
        assertEquals(original.durationMillis(), hydrated.durationMillis());
        assertEquals(original.tickCount(), hydrated.tickCount());
        assertEquals(original.voiceCount(), hydrated.voiceCount());
        assertEquals(original.loudnessOffsetDb(), hydrated.loudnessOffsetDb());
        assertEquals(original.sourceSha256(), hydrated.sourceSha256());
        assertEquals(original.optionsHash(), hydrated.optionsHash());
        assertEquals(original.dictionarySha256(), hydrated.dictionarySha256());
        assertEquals(original.bankComplete(), hydrated.bankComplete());

        for (int t = 0; t < original.tickCount(); t++) {
            assertEquals(original.tickStart(t), hydrated.tickStart(t));
            assertEquals(original.tickEnd(t), hydrated.tickEnd(t));
        }
        for (int i = 0; i < original.voiceCount(); i++) {
            assertEquals(original.instrument(i), hydrated.instrument(i));
            assertEquals(original.variantId(i), hydrated.variantId(i));
            assertEquals(original.soundKey(i), hydrated.soundKey(i));
            assertEquals(original.attenuationDistance(i), hydrated.attenuationDistance(i));
            assertEquals(original.sourceDurationMillis(i), hydrated.sourceDurationMillis(i));
            assertEquals(original.soundPitchMultiplier(i), hydrated.soundPitchMultiplier(i));
            assertEquals(original.soundVolumeMultiplier(i), hydrated.soundVolumeMultiplier(i));
            assertEquals(original.baseFreqHz(i), hydrated.baseFreqHz(i));
            assertEquals(original.pitch(i), hydrated.pitch(i));
            assertEquals(original.volume(i), hydrated.volume(i));
            assertEquals(original.salience(i), hydrated.salience(i));
            assertEquals(original.brightness(i), hydrated.brightness(i));
            assertEquals(original.seed(i), hydrated.seed(i));
        }
    }

    @Test
    void roundTripHandlesEmptySequenceAndCompressesMultiVoiceSequence() throws Exception {
        Path dir = tempDir.resolve("cmp");
        CompiledSfxCache cache = new CompiledSfxCache(dir, true, 64, 1024 * 1024, logger);

        CompiledSfx empty = CompiledSfx.empty(SfxId.shared("silence"), 250, "emptysha", 7L, palette);
        String emptyKey = CompiledSfxCache.computeKey("emptysha", 7L, "", false);
        cache.put(emptyKey, empty);
        CompiledSfx emptyBack = cache.get(emptyKey, SfxId.shared("silence_copy"), palette);
        assertNotNull(emptyBack);
        assertEquals(0, emptyBack.voiceCount());
        assertEquals(0, emptyBack.tickCount());

        CompiledSfx large = sampleDictionaryCompiled(SfxId.shared("big"), 80, 6, false);
        String largeKey = CompiledSfxCache.computeKey(large.sourceSha256(), large.optionsHash(),
                large.dictionarySha256(), large.bankComplete());
        cache.put(largeKey, large);
        long onDiskBytes = Files.size(dir.resolve(largeKey + CompiledSfxCache.FILE_EXTENSION));
        // Naive uncompressed per-voice arrays + keys exceed ~60 bytes/voice (~28.8 KB for 480 voices)
        int approxNaiveBytes = large.voiceCount() * 60;
        assertTrue(onDiskBytes < approxNaiveBytes / 3,
                "Expected compact compressed .esfx (<" + (approxNaiveBytes / 3) + " B), got " + onDiskBytes + " B");
    }

    @Test
    void keyChangesWhenAnyCompilationInputChanges() {
        String base = CompiledSfxCache.computeKey("shaA", 1L, "dictA", true);
        assertNotEquals(base, CompiledSfxCache.computeKey("shaB", 1L, "dictA", true));
        assertNotEquals(base, CompiledSfxCache.computeKey("shaA", 2L, "dictA", true));
        assertNotEquals(base, CompiledSfxCache.computeKey("shaA", 1L, "dictB", true));
        assertNotEquals(base, CompiledSfxCache.computeKey("shaA", 1L, "dictA", false));
    }

    @Test
    void corruptEntryIsDeletedAndRewrittenCleanly() throws Exception {
        Path dir = tempDir.resolve("corrupt");
        CompiledSfxCache cache = new CompiledSfxCache(dir, true, 16, 1024 * 1024, logger);
        CompiledSfx original = sampleDictionaryCompiled(SfxId.shared("hit"), 4, 2, true);
        String key = CompiledSfxCache.computeKey(original.sourceSha256(), original.optionsHash(),
                original.dictionarySha256(), original.bankComplete());
        cache.put(key, original);

        Path file = dir.resolve(key + CompiledSfxCache.FILE_EXTENSION);
        byte[] bytes = Files.readAllBytes(file);
        bytes[bytes.length - 1] ^= 0xFF; // flip compressed payload byte -> CRC/inflate failure
        Files.write(file, bytes);

        assertNull(cache.get(key, original.id(), palette));
        assertFalse(Files.exists(file), "Corrupt cache entry should be removed");

        cache.put(key, original);
        assertNotNull(cache.get(key, original.id(), palette));
    }

    @Test
    void pruningEvictsOldestEntriesWhenMaxEntriesExceeded() throws Exception {
        Path dir = tempDir.resolve("prune");
        CompiledSfxCache cache = new CompiledSfxCache(dir, true, 2, 1024 * 1024, logger);
        for (int i = 0; i < 4; i++) {
            String key = CompiledSfxCache.computeKey("sha" + i, 1L, "", false);
            cache.put(key, CompiledSfx.empty(SfxId.shared("s" + i), 100, "sha" + i, 1L, palette));
            Files.setLastModifiedTime(dir.resolve(key + CompiledSfxCache.FILE_EXTENSION),
                    FileTime.fromMillis(1_700_000_000_000L + i * 10_000L));
        }
        // Trigger one more write so pruning runs against the controlled timestamps
        String finalKey = CompiledSfxCache.computeKey("sha_final", 1L, "", false);
        cache.put(finalKey, CompiledSfx.empty(SfxId.shared("final"), 100, "sha_final", 1L, palette));

        try (Stream<Path> list = Files.list(dir)) {
            List<Path> remaining = list.filter(p -> p.toString().endsWith(CompiledSfxCache.FILE_EXTENSION)).toList();
            assertEquals(2, remaining.size());
        }
        assertTrue(cache.evictions() >= 3);
    }
}
