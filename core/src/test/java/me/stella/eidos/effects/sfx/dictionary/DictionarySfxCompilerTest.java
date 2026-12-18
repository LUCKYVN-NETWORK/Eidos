package me.stella.eidos.effects.sfx.dictionary;

import me.stella.eidos.effects.sfx.SfxConfig;
import me.stella.eidos.effects.sfx.SfxId;
import me.stella.eidos.effects.sfx.codec.ClientDecodedWave;
import me.stella.eidos.effects.sfx.codec.PcmAudio;
import me.stella.eidos.effects.sfx.dsp.CompiledSfx;
import me.stella.eidos.platform.bridge.SoundAssetSource;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayInputStream;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.*;

/**
 * End-to-end tests for {@link DictionarySfxCompiler}: 3-stage lookup, gameplay-signal deny list,
 * stereo exclusion, subtitle penalty, descriptor-only fallback vs full wave-bank NN-OMP, revoicing,
 * and exact {@code (eventKey, solvedSeed, packetPitch, packetVol, attenuationDist)} emission.
 */
class DictionarySfxCompilerTest {

    @TempDir
    Path tempDir;

    @Test
    void fullWaveBankVsDescriptorOnlyAndExactEmissionContracts() throws Exception {
        SyntheticDictionaryFixtures.DictionaryBundle bundle =
                SyntheticDictionaryFixtures.buildRichSyntheticDictionary("1.21.11");
        EsdxIndex index = bundle.index();

        int sr = 24_000;
        // Target 1: 587 Hz harp-like pluck -> should match harp/flute with pitch solving + exact leaf emission
        int len = sr / 2;
        float[] query587 = new float[len];
        for (int i = 0; i < len; i++) {
            double t = (double) i / sr;
            double atk = Math.min(1.0d, t / 0.004d);
            query587[i] = (float) (0.72d * atk * Math.exp(-t / 0.22d) * (
                    0.70d * Math.sin(2.0d * Math.PI * 587.33d * t)
                            + 0.22d * Math.sin(4.0d * Math.PI * 587.33d * t)
                            + 0.08d * Math.sin(6.0d * Math.PI * 587.33d * t)));
        }

        // 1. Descriptor-only fallback (bankStore == null)
        SfxConfig cfg = SfxConfig.builder().subtitlePenalty(0.25f).build();
        CompiledSfx descOnly = DictionarySfxCompiler.compile(
                SfxId.shared("q587_desc"), new PcmAudio(query587, sr), "sha-q587", cfg, index, null, () -> false);
        assertTrue(descOnly.isDictionaryBacked());
        assertFalse(descOnly.bankComplete());
        assertEquals(index.sha256(), descOnly.dictionarySha256());
        assertTrue(descOnly.voiceCount() >= 1);
        verifyEmittedVoicesAgainstIndex(descOnly, index);

        // 2. Full wave-bank NN-OMP
        AtomicLong clock = new AtomicLong(1_000L);
        try (WaveBankStore store = new WaveBankStore(
                index,
                tempDir.resolve("bank"),
                new ByteArrayInputStream(bundle.eswbBytes()),
                false,
                WaveBankStore.FetchMode.LAZY,
                WaveBankStore.DEFAULT_CDN_BASE_URL,
                WaveBankStore.DEFAULT_L1_BYTES,
                WaveBankStore.DEFAULT_L2_BYTES,
                60_000L,
                null,
                clock::get,
                Logger.getLogger("DictCompilerTest")
        )) {
            assertTrue(store.isBankComplete());
            CompiledSfx full = DictionarySfxCompiler.compile(
                    SfxId.shared("q587_full"), new PcmAudio(query587, sr), "sha-q587", cfg, index, store, () -> false);
            assertTrue(full.isDictionaryBacked());
            assertTrue(full.bankComplete());
            assertTrue(full.voiceCount() >= 1);
            verifyEmittedVoicesAgainstIndex(full, index);

            // Revoicing helper must locate a valid transposed dictionary hit
            DictionarySfxCompiler.RevoicedHit hit = DictionarySfxCompiler.revoice(index, 1, 880.0d, 0.25f);
            assertNotNull(hit);
            assertTrue(hit.leafId() >= 0 && hit.leafId() < index.leafCount());
            assertEquals(index.leafSeed(hit.leafId()), hit.seed());
            float eff = ClientSoundMirror.effectivePitch(hit.packetPitch(), hit.leafPitchMultiplier());
            assertTrue(eff >= 0.5f && eff <= 2.0f);
        }
    }

    @Test
    void gameplayDenyListStereoExclusionAndSubtitlePenaltyAreEnforced() throws Exception {
        SyntheticDictionaryFixtures.WaveSpec tone =
                SyntheticDictionaryFixtures.waveFromResource("/sfx/synthetic/synth_harp_440.ogg", false);
        SyntheticDictionaryFixtures.WaveSpec deniedWave =
                SyntheticDictionaryFixtures.waveFromResource("/sfx/synthetic/synth_bit_440.ogg", true);
        SyntheticDictionaryFixtures.WaveSpec stereoWave =
                SyntheticDictionaryFixtures.waveFromResource("/sfx/synthetic/synth_stereo_pad.ogg", false);

        // Two events share wave 0 (tone): one subtitled, one unsubtitled; plus denied event & stereo event
        List<SyntheticDictionaryFixtures.EventSpec> events = List.of(
                new SyntheticDictionaryFixtures.EventSpec("minecraft:entity.creeper.primed", true, true, List.of(
                        new SyntheticDictionaryFixtures.LeafSpec(0, 1.0f, 1.0f, 16, 0, (byte) 0),
                        new SyntheticDictionaryFixtures.LeafSpec(1, 1.0f, 1.0f, 16, 0, (byte) 0)
                )),
                new SyntheticDictionaryFixtures.EventSpec("eidos:ambient.stereo", false, false, List.of(
                        new SyntheticDictionaryFixtures.LeafSpec(2, 1.0f, 1.0f, 32, 0, (byte) 0)
                )),
                new SyntheticDictionaryFixtures.EventSpec("eidos:subtitled.harp", true, false, List.of(
                        new SyntheticDictionaryFixtures.LeafSpec(0, 1.0f, 1.0f, 16, 0, (byte) 0)
                )),
                new SyntheticDictionaryFixtures.EventSpec("eidos:clean.harp", false, false, List.of(
                        new SyntheticDictionaryFixtures.LeafSpec(0, 0.8f, 0.8f, 24, 3, (byte) 0)
                ))
        );
        SyntheticDictionaryFixtures.DictionaryBundle bundle = SyntheticDictionaryFixtures.assemble(
                "1.21.11", List.of(tone, deniedWave, stereoWave), events);

        assertTrue(GameplaySignalFilter.isDenied("minecraft:entity.creeper.primed"));
        assertTrue(GameplaySignalFilter.isDenied("minecraft:entity.warden.roar"));
        assertTrue(GameplaySignalFilter.isDenied("minecraft:entity.tnt.primed"));
        assertFalse(GameplaySignalFilter.isDenied("eidos:clean.harp"));

        float[] query = tone.decoded().toNormalizedFloats();
        float[] query24k = ClientSoundMirror.resample(
                tone.decoded(), 1.0f, 24_000, ClientSoundMirror.ResampleMode.KAISER_SINC);

        AtomicLong clock = new AtomicLong(1_000L);
        try (WaveBankStore store = new WaveBankStore(
                bundle.index(),
                tempDir.resolve("filter-bank"),
                new ByteArrayInputStream(bundle.eswbBytes()),
                false,
                WaveBankStore.FetchMode.LAZY,
                WaveBankStore.DEFAULT_CDN_BASE_URL,
                WaveBankStore.DEFAULT_L1_BYTES,
                WaveBankStore.DEFAULT_L2_BYTES,
                60_000L,
                null,
                clock::get,
                Logger.getLogger("FilterTest")
        )) {
            SfxConfig cfg = SfxConfig.builder().subtitlePenalty(0.50f).build();
            CompiledSfx compiled = DictionarySfxCompiler.compile(
                    SfxId.shared("filter_check"), new PcmAudio(query24k, 24_000), "sha-filter",
                    cfg, bundle.index(), store, () -> false);

            assertTrue(compiled.voiceCount() >= 1);
            Set<String> emittedKeys = new HashSet<>();
            for (int v = 0; v < compiled.voiceCount(); v++) {
                emittedKeys.add(compiled.soundKey(v));
                assertNotEquals("minecraft:entity.creeper.primed", compiled.soundKey(v));
                assertNotEquals("eidos:ambient.stereo", compiled.soundKey(v));
            }
            assertTrue(emittedKeys.contains("eidos:clean.harp"),
                    "Unsubtitled eidos:clean.harp should beat subtitled eidos:subtitled.harp, got: " + emittedKeys);
            assertFalse(emittedKeys.contains("eidos:subtitled.harp"),
                    "Subtitled event should lose to identical unsubtitled event under penalty=0.5");

            // Check exact leaf multipliers & solved seed on emitted eidos:clean.harp voice
            int v0 = 0;
            assertEquals("eidos:clean.harp", compiled.soundKey(v0));
            assertEquals(3, bundle.index().leafSeedAttempt(compiled.variantId(v0)));
            assertEquals(ClientSoundMirror.seedForAttempt(3), compiled.seed(v0));
            assertEquals(0.8f, compiled.soundPitchMultiplier(v0), 1e-6f);
            assertEquals(0.8f, compiled.soundVolumeMultiplier(v0), 1e-6f);
            assertEquals(24, compiled.attenuationDistance(v0));
            float effPitch = ClientSoundMirror.effectivePitch(compiled.pitch(v0), compiled.soundPitchMultiplier(v0));
            assertEquals(1.0f, effPitch, 0.15f);
            assertTrue(compiled.volume(v0) > 0.0f);
        }
        assertTrue(query.length > 0);
    }

    @Test
    void fallsBackToNineInstrumentPaletteWhenDictionaryDisabledOrUnavailable() {
        int sr = 24_000;
        float[] tone = new float[sr / 4];
        for (int i = 0; i < tone.length; i++) {
            tone[i] = (float) (0.7d * Math.sin(2.0d * Math.PI * 440.0d * i / sr));
        }
        VanillaSoundDictionary unavailable = new VanillaSoundDictionary(
                SoundAssetSource.NONE, tempDir.resolve("none"), SfxConfig.defaults(), null,
                System::currentTimeMillis, Logger.getLogger("FallbackTest"));

        CompiledSfx compiled = DictionarySfxCompiler.compile(
                SfxId.shared("fallback_440"), new PcmAudio(tone, sr), "sha-fb",
                SfxConfig.defaults(), unavailable, () -> false);
        assertFalse(compiled.isDictionaryBacked());
        assertEquals("", compiled.dictionarySha256());
        assertTrue(compiled.voiceCount() >= 1);
        assertTrue(compiled.soundKey(0).startsWith("minecraft:block.note_block."));
        unavailable.close();
    }

    @Test
    void everySyntheticLeafSelfResolvesAndWarmVsColdL2CacheIsBitIdentical() throws Exception {
        SyntheticDictionaryFixtures.DictionaryBundle bundle =
                SyntheticDictionaryFixtures.buildRichSyntheticDictionary("1.21.11");
        EsdxIndex index = bundle.index();

        // 1. 100% leaf self-resolution via (eventKey, seed) through ClientSoundMirror.LegacyRandom
        for (int leaf = 0; leaf < index.leafCount(); leaf++) {
            int evId = index.leafEventId(leaf);
            int firstLeaf = index.eventFirstLeaf(evId);
            int leafCount = index.eventLeafCount(evId);
            int totalWeight = index.eventTotalWeight(evId);
            assertEquals(leafCount, totalWeight, "Unit-weight synthetic fixture expected");
            int choice = new ClientSoundMirror.LegacyRandom(index.leafSeed(leaf)).nextInt(totalWeight);
            assertEquals(leaf, firstLeaf + choice,
                    "Leaf " + leaf + " of event " + index.eventKey(evId)
                            + " did not self-resolve for attempt=" + index.leafSeedAttempt(leaf));
        }

        // 2. Warm vs cold L2 cache must produce bit-identical CompiledSfx
        int sr = 24_000;
        int n = sr / 2;
        float[] chord = new float[n];
        for (int i = 0; i < n; i++) {
            double t = (double) i / sr;
            double env = Math.min(1.0d, i / 120.0d) * Math.min(1.0d, (n - 1 - i) / 120.0d);
            chord[i] = (float) (0.30d * env * (Math.sin(2.0d * Math.PI * 261.6256d * t)
                    + Math.sin(2.0d * Math.PI * 329.6276d * t)
                    + Math.sin(2.0d * Math.PI * 391.9954d * t)));
        }
        float[] warmer = new float[n];
        for (int i = 0; i < n; i++) {
            double t = (double) i / sr;
            double env = Math.min(1.0d, i / 120.0d) * Math.min(1.0d, (n - 1 - i) / 120.0d);
            warmer[i] = (float) (0.65d * env * Math.sin(2.0d * Math.PI * 330.0d * t));
        }

        SfxConfig cfg = SfxConfig.builder().subtitlePenalty(0.15f).build();
        AtomicLong clock = new AtomicLong(1_000L);
        CompiledSfx cold;
        CompiledSfx warmSame;
        CompiledSfx warmAfterOther;
        try (WaveBankStore coldStore = new WaveBankStore(
                index, tempDir.resolve("cold-bank"), new ByteArrayInputStream(bundle.eswbBytes()),
                false, WaveBankStore.FetchMode.LAZY, WaveBankStore.DEFAULT_CDN_BASE_URL,
                WaveBankStore.DEFAULT_L1_BYTES, WaveBankStore.DEFAULT_L2_BYTES, 60_000L,
                null, clock::get, Logger.getLogger("ColdTest"))) {
            assertEquals(0L, coldStore.l2CacheBytes());
            cold = DictionarySfxCompiler.compile(
                    SfxId.shared("det"), new PcmAudio(chord, sr), "sha-det", cfg, index, coldStore, () -> false);
            assertTrue(coldStore.l2CacheBytes() > 0L);
            warmSame = DictionarySfxCompiler.compile(
                    SfxId.shared("det"), new PcmAudio(chord, sr), "sha-det", cfg, index, coldStore, () -> false);
        }
        try (WaveBankStore prewarmedStore = new WaveBankStore(
                index, tempDir.resolve("warm-bank"), new ByteArrayInputStream(bundle.eswbBytes()),
                false, WaveBankStore.FetchMode.LAZY, WaveBankStore.DEFAULT_CDN_BASE_URL,
                WaveBankStore.DEFAULT_L1_BYTES, WaveBankStore.DEFAULT_L2_BYTES, 60_000L,
                null, clock::get, Logger.getLogger("WarmTest"))) {
            // Prime L2 with a nearby pitch first to catch any un-snapped pitch cache pollution
            DictionarySfxCompiler.compile(
                    SfxId.shared("primer"), new PcmAudio(warmer, sr), "sha-primer", cfg, index, prewarmedStore, () -> false);
            warmAfterOther = DictionarySfxCompiler.compile(
                    SfxId.shared("det"), new PcmAudio(chord, sr), "sha-det", cfg, index, prewarmedStore, () -> false);
        }

        assertEquals(CompiledSfx.ANALYZER_VERSION, cold.analyzerVersion());
        assertCompiledBitIdentical(cold, warmSame);
        assertCompiledBitIdentical(cold, warmAfterOther);
    }

    @Test
    void stftAndDescriptorSynthesizedAtomsMaintainEnergyScaleParity() throws Exception {
        SyntheticDictionaryFixtures.DictionaryBundle bundle =
                SyntheticDictionaryFixtures.buildRichSyntheticDictionary("1.21.11");
        EsdxIndex index = bundle.index();
        float[] testPitches = {0.75f, 1.0f, 1.45f};

        StringBuilder failures = new StringBuilder();
        byte[] inv = index.descPitchInvariantArray();
        for (int w = 0; w < index.waveCount(); w++) {
            if (index.waveIsStereo(w)) {
                continue;
            }
            int off = index.pitchInvariantOffset(w);
            float flat = EsdxFormat.dequantizeUnit(inv[off]);
            double centroidHz = Math.pow(2.0d, index.descLogCentroid(w));
            ClientDecodedWave decoded = bundle.waves().get(w).decoded();
            double[] descTotals = new double[testPitches.length];
            for (int pi = 0; pi < testPitches.length; pi++) {
                float p = testPitches[pi];
                float[] resampled = ClientSoundMirror.resample(
                        decoded, p, ClientSoundMirror.DEFAULT_ANALYSIS_SAMPLE_RATE,
                        ClientSoundMirror.ResampleMode.KAISER_SINC);
                int stftTicks = Math.max(1, (resampled.length + 1200 - 1) / 1200);
                float[] stftPow = DictionarySfxCompiler.computeTickBandPower(resampled, stftTicks);
                double stftTotal = 0.0d;
                for (float v : stftPow) {
                    stftTotal += v;
                }
                int six = (int) Math.round(12.0d * (Math.log(p) / Math.log(2.0d)) * 32.0d);
                WaveBankStore.PitchedAtom descAtom = DictionarySfxCompiler.synthesizeDescriptorAtom(index, w, p, six);
                double descTotal = descAtom.totalEnergy();
                descTotals[pi] = descTotal;
                double ratio = descTotal / Math.max(1e-12d, stftTotal);
                assertTrue(descTotal > 0.0d && Double.isFinite(descTotal));
                // In-band waves (below ultrasonic rolloff): verify tight energy parity against STFT
                if (centroidHz < 6000.0d && flat < 0.15f) {
                    if (ratio < 0.55d || ratio > 1.70d) {
                        failures.append(String.format(Locale.ROOT,
                                "wave=%d p=%.2f stft=%.5f desc=%.5f ratio=%.3f; ", w, p, stftTotal, descTotal, ratio));
                    }
                } else if (centroidHz < 6000.0d) {
                    // Partial broadband waves (e.g. snare with >12 kHz native noise): looser upper bound
                    if (ratio < 0.50d || ratio > 2.40d) {
                        failures.append(String.format(Locale.ROOT,
                                "wave=%d p=%.2f stft=%.5f desc=%.5f ratio=%.3f; ", w, p, stftTotal, descTotal, ratio));
                    }
                }
            }
            // High-frequency ultrasonic waves (e.g. hat at 8.5 kHz) must attenuate monotonically as pitch pushes energy past 12 kHz Nyquist
            if (centroidHz >= 6000.0d) {
                assertTrue(descTotals[0] > descTotals[1] && descTotals[1] > descTotals[2],
                        "High-frequency wave " + w + " descriptor energy must roll off monotonically with upward pitch");
            }
        }
        assertTrue(failures.isEmpty(), "Descriptor atom energy out of parity: " + failures);
    }

    private static void assertCompiledBitIdentical(CompiledSfx a, CompiledSfx b) {
        assertEquals(a.durationMillis(), b.durationMillis());
        assertEquals(a.tickCount(), b.tickCount());
        assertEquals(a.voiceCount(), b.voiceCount());
        assertEquals(Float.floatToRawIntBits(a.loudnessOffsetDb()), Float.floatToRawIntBits(b.loudnessOffsetDb()));
        for (int t = 0; t < a.tickCount(); t++) {
            assertEquals(a.tickStart(t), b.tickStart(t), "tickStart mismatch at t=" + t);
            assertEquals(a.tickEnd(t), b.tickEnd(t), "tickEnd mismatch at t=" + t);
        }
        for (int v = 0; v < a.voiceCount(); v++) {
            assertEquals(a.variantId(v), b.variantId(v), "variantId mismatch at v=" + v);
            assertEquals(a.soundKey(v), b.soundKey(v), "soundKey mismatch at v=" + v);
            assertEquals(a.seed(v), b.seed(v), "seed mismatch at v=" + v);
            assertEquals(a.attenuationDistance(v), b.attenuationDistance(v), "att mismatch at v=" + v);
            assertEquals(a.sourceDurationMillis(v), b.sourceDurationMillis(v), "dur mismatch at v=" + v);
            assertEquals(a.salience(v), b.salience(v), "salience mismatch at v=" + v);
            assertEquals(Float.floatToRawIntBits(a.pitch(v)), Float.floatToRawIntBits(b.pitch(v)), "pitch mismatch at v=" + v);
            assertEquals(Float.floatToRawIntBits(a.volume(v)), Float.floatToRawIntBits(b.volume(v)), "vol mismatch at v=" + v);
            assertEquals(Float.floatToRawIntBits(a.baseFreqHz(v)), Float.floatToRawIntBits(b.baseFreqHz(v)), "baseFreq mismatch at v=" + v);
            assertEquals(Float.floatToRawIntBits(a.brightness(v)), Float.floatToRawIntBits(b.brightness(v)), "bright mismatch at v=" + v);
            assertEquals(Float.floatToRawIntBits(a.soundPitchMultiplier(v)), Float.floatToRawIntBits(b.soundPitchMultiplier(v)));
            assertEquals(Float.floatToRawIntBits(a.soundVolumeMultiplier(v)), Float.floatToRawIntBits(b.soundVolumeMultiplier(v)));
        }
    }

    private static void verifyEmittedVoicesAgainstIndex(CompiledSfx compiled, EsdxIndex index) {
        for (int v = 0; v < compiled.voiceCount(); v++) {
            int leafId = compiled.variantId(v);
            assertTrue(leafId >= 0 && leafId < index.leafCount(), "Invalid variantId=" + leafId);
            int evId = index.leafEventId(leafId);
            assertEquals(index.eventKey(evId), compiled.soundKey(v));
            assertFalse(index.eventDeniedGameplay(evId), "Denied gameplay event leaked: " + compiled.soundKey(v));
            assertFalse(index.waveIsStereo(index.leafWaveId(leafId)), "Stereo wave leaked");
            assertEquals(index.leafSeed(leafId), compiled.seed(v));
            int firstLeaf = index.eventFirstLeaf(evId);
            int leafCount = index.eventLeafCount(evId);
            int totalWeight = index.eventTotalWeight(evId);
            if (leafCount == totalWeight) {
                int chosen = new ClientSoundMirror.LegacyRandom(compiled.seed(v)).nextInt(totalWeight);
                assertEquals(leafId, firstLeaf + chosen,
                        "Voice " + v + " seed did not resolve to emitted leafId=" + leafId);
            }
            assertEquals(index.leafAttenuationDistance(leafId), compiled.attenuationDistance(v));
            assertEquals(index.leafPitchMultiplier(leafId), compiled.soundPitchMultiplier(v), 1e-6f);
            assertEquals(index.leafVolumeMultiplier(leafId), compiled.soundVolumeMultiplier(v), 1e-6f);
            assertTrue(compiled.sourceDurationMillis(v) >= 20);
            assertTrue(compiled.volume(v) > 0.0f && Float.isFinite(compiled.volume(v)));
            float effPitch = ClientSoundMirror.effectivePitch(compiled.pitch(v), compiled.soundPitchMultiplier(v));
            assertTrue(effPitch >= ClientSoundMirror.MIN_EFFECTIVE_PITCH
                    && effPitch <= ClientSoundMirror.MAX_EFFECTIVE_PITCH);
        }
    }
}
