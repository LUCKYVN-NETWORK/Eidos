package me.stella.eidos.effects.sfx.dictionary;

import me.stella.eidos.effects.sfx.SfxConfig;
import me.stella.eidos.effects.sfx.SfxId;
import me.stella.eidos.effects.sfx.codec.PcmAudio;
import me.stella.eidos.effects.sfx.dsp.CompiledSfx;
import me.stella.eidos.platform.bridge.SoundAssetSource;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayInputStream;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.List;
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

    private static void verifyEmittedVoicesAgainstIndex(CompiledSfx compiled, EsdxIndex index) {
        for (int v = 0; v < compiled.voiceCount(); v++) {
            int leafId = compiled.variantId(v);
            assertTrue(leafId >= 0 && leafId < index.leafCount(), "Invalid variantId=" + leafId);
            int evId = index.leafEventId(leafId);
            assertEquals(index.eventKey(evId), compiled.soundKey(v));
            assertFalse(index.eventDeniedGameplay(evId), "Denied gameplay event leaked: " + compiled.soundKey(v));
            assertFalse(index.waveIsStereo(index.leafWaveId(leafId)), "Stereo wave leaked");
            assertEquals(index.leafSeed(leafId), compiled.seed(v));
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
