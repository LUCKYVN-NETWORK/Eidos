package me.stella.eidos.cook.sfx.pipeline;

import me.stella.eidos.cook.sfx.assets.AssetIndexReader;
import me.stella.eidos.cook.sfx.assets.MojangAssetFetcher;
import me.stella.eidos.cook.sfx.assets.SoundsManifestParser;
import me.stella.eidos.cook.sfx.assets.VersionSpec;
import me.stella.eidos.cook.sfx.cli.CookReport;
import me.stella.eidos.cook.sfx.cli.CookSfxOptions;
import me.stella.eidos.effects.sfx.codec.ClientDecodedWave;
import me.stella.eidos.effects.sfx.codec.OggVorbisDecoderSupport;
import me.stella.eidos.effects.sfx.dictionary.ClientSoundMirror;
import me.stella.eidos.effects.sfx.dictionary.EsdxFormat;
import me.stella.eidos.effects.sfx.dictionary.EsdxIndex;
import me.stella.eidos.effects.sfx.dictionary.EsdxReader;
import me.stella.eidos.effects.sfx.dictionary.EsdxWriter;
import me.stella.eidos.effects.sfx.dictionary.GameplaySignalFilter;
import me.stella.eidos.effects.sfx.dictionary.WaveDescriptorExtractor;
import org.jetbrains.annotations.Nullable;

import java.net.http.HttpClient;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;

/**
 * Deterministic per-version compiler producing {@code vanilla.esdx} dictionary indexes
 * (and optional {@code vanilla.eswb} wave banks) using {@code eidos-core}'s client-exact codecs,
 * seed solver, descriptor extractor, and binary format writers.
 */
public final class VersionCookPipeline {

    private record DecodedWaveMeta(int sampleRate, int channels, int frameCount) {
    }

    private record TempLeaf(
            String eventKey,
            String waveSha1,
            float volumeMultiplier,
            float pitchMultiplier,
            int attenuationDistance,
            int seedAttempt,
            byte flags,
            boolean pathDenied
    ) {
    }

    private VersionCookPipeline() {
    }

    /**
     * Checks whether existing outputs match {@code spec}; if outdated or forced, resolves assets and cooks
     * {@code vanilla.esdx} (and optional {@code vanilla.eswb}). Returns {@code null} when assets are unavailable offline.
     */
    public static @Nullable CookReport cookIfNeeded(VersionSpec spec,
                                                    CookSfxOptions options,
                                                    List<Path> localAssetRoots,
                                                    Path cacheAssetsRoot,
                                                    @Nullable HttpClient http) throws Exception {
        Objects.requireNonNull(spec, "spec cannot be null");
        Objects.requireNonNull(options, "options cannot be null");

        Path outVerDir = options.cookDir().resolve("out").resolve(spec.mcVersion());
        Path esdxOut = outVerDir.resolve("vanilla.esdx");
        Path eswbOut = outVerDir.resolve("vanilla.eswb");

        if (!options.force() && !options.report() && isOutputUpToDate(esdxOut, eswbOut, options.bundleAudio(), spec)) {
            if (!options.bundleAudio()) {
                Files.deleteIfExists(eswbOut);
            }
            System.out.println("[cook-sfx] " + spec.mcVersion() + ": up-to-date -> "
                    + options.cookDir().relativize(esdxOut));
            return null;
        }

        byte[] indexJsonBytes = MojangAssetFetcher.resolveAssetIndexBytes(
                localAssetRoots, cacheAssetsRoot, spec.indexId(), spec.indexSha1(), options.fetch(), http);
        if (indexJsonBytes == null) {
            System.out.println("[cook-sfx] " + spec.mcVersion()
                    + ": no local Minecraft assets found for index " + spec.indexId()
                    + " (" + spec.indexSha1() + ") and -Dcook.sfx.fetch=false; skipping");
            return null;
        }

        return cookVersion(
                spec, indexJsonBytes, localAssetRoots, cacheAssetsRoot,
                options.fetch(), http, options.bundleAudio(), options.maxSeconds(), esdxOut, eswbOut);
    }

    private static CookReport cookVersion(VersionSpec spec,
                                          byte[] indexJsonBytes,
                                          List<Path> localRoots,
                                          Path cacheRoot,
                                          boolean fetch,
                                          @Nullable HttpClient http,
                                          boolean bundleAudio,
                                          double maxSeconds,
                                          Path esdxOut,
                                          Path eswbOut) throws Exception {
        Map<String, AssetIndexReader.AssetObject> objects = AssetIndexReader.parse(indexJsonBytes);
        AssetIndexReader.AssetObject soundsJsonObj = objects.get("minecraft/sounds.json");
        if (soundsJsonObj == null) {
            throw new IllegalStateException(
                    spec.mcVersion() + ": minecraft/sounds.json missing from asset index " + spec.indexId());
        }
        byte[] soundsJsonBytes = MojangAssetFetcher.resolveObjectBytes(
                soundsJsonObj.hash(), localRoots, cacheRoot, fetch, http);
        if (soundsJsonBytes == null) {
            throw new IllegalStateException(
                    spec.mcVersion() + ": unable to obtain minecraft/sounds.json (" + soundsJsonObj.hash() + ")");
        }

        Map<String, ClientSoundMirror.SoundEventDef> graph = SoundsManifestParser.parse(soundsJsonBytes);
        CookReport report = new CookReport();
        report.definedEvents = graph.size();

        List<String> sortedEventKeys = new ArrayList<>(graph.keySet());
        sortedEventKeys.sort(String::compareTo);

        Map<String, byte[]> waveRawBytes = new TreeMap<>();
        Map<String, Integer> waveByteLengths = new HashMap<>();
        Map<String, DecodedWaveMeta> waveMeta = new HashMap<>();
        Map<String, WaveDescriptorExtractor.ExtractedDescriptor> waveDescriptors = new HashMap<>();

        List<TempLeaf> resolvedLeaves = new ArrayList<>();
        List<String> activeEventKeys = new ArrayList<>();
        Map<String, Integer> eventTotalWeights = new HashMap<>();
        Map<String, Byte> eventFlagsMap = new HashMap<>();

        for (String eventKey : sortedEventKeys) {
            ClientSoundMirror.SoundEventDef def = graph.get(eventKey);
            List<ClientSoundMirror.ResolvedSound> leaves = ClientSoundMirror.flattenLeaves(graph, eventKey);
            if (leaves.isEmpty()) {
                report.skippedEmpty++;
                continue;
            }
            int totalWeight = ClientSoundMirror.totalEventWeight(graph, eventKey);
            if (totalWeight <= 0) {
                report.skippedZeroWeight++;
                continue;
            }

            List<TempLeaf> eventLeaves = new ArrayList<>();
            boolean stereoPresent = false;
            boolean eventDenied = GameplaySignalFilter.isDenied(eventKey);

            for (ClientSoundMirror.ResolvedSound leaf : leaves) {
                if (leaf.stream()) {
                    report.skippedStream++;
                    continue;
                }
                if (GameplaySignalFilter.isMusic(eventKey, leaf.soundPath())) {
                    report.skippedMusic++;
                    continue;
                }

                String objKey = AssetIndexReader.toAssetObjectKey(leaf.soundPath());
                AssetIndexReader.AssetObject obj = objects.get(objKey);
                if (obj == null) {
                    report.skippedMissingObject++;
                    continue;
                }

                String sha1Hex = obj.hash().toLowerCase(Locale.ROOT);
                DecodedWaveMeta meta = waveMeta.get(sha1Hex);
                if (meta == null) {
                    byte[] ogg = MojangAssetFetcher.resolveObjectBytes(sha1Hex, localRoots, cacheRoot, fetch, http);
                    if (ogg == null) {
                        report.skippedMissingObject++;
                        continue;
                    }
                    ClientDecodedWave decoded;
                    try {
                        decoded = OggVorbisDecoderSupport.decodeClientNative(ogg, () -> false);
                    } catch (Throwable decodeFailure) {
                        report.skippedDecodeError++;
                        continue;
                    }
                    double durSec = (double) decoded.frameCount() / decoded.sampleRate();
                    if (durSec > maxSeconds) {
                        report.skippedTooLong++;
                        continue;
                    }
                    WaveDescriptorExtractor.ExtractedDescriptor extracted = WaveDescriptorExtractor.extract(decoded);
                    meta = new DecodedWaveMeta(decoded.sampleRate(), decoded.channels(), decoded.frameCount());
                    waveByteLengths.put(sha1Hex, ogg.length);
                    if (bundleAudio) {
                        waveRawBytes.put(sha1Hex, ogg);
                    }
                    waveMeta.put(sha1Hex, meta);
                    waveDescriptors.put(sha1Hex, extracted);
                } else {
                    double durSec = (double) meta.frameCount() / meta.sampleRate();
                    if (durSec > maxSeconds) {
                        report.skippedTooLong++;
                        continue;
                    }
                }

                int attempt = ClientSoundMirror.solveSeedAttempt(
                        graph, eventKey, leaf.leafIndex(), ClientSoundMirror.DEFAULT_MAX_SEED_ATTEMPTS);
                if (attempt < 0) {
                    report.skippedUnreachableSeed++;
                    continue;
                }
                report.maxSeedAttempt = Math.max(report.maxSeedAttempt, attempt);

                if (meta.channels() > 1) {
                    stereoPresent = true;
                }
                byte leafFlags = 0;
                if (leaf.preload()) {
                    leafFlags |= EsdxFormat.LEAF_PRELOAD;
                }
                eventLeaves.add(new TempLeaf(
                        eventKey,
                        sha1Hex,
                        leaf.volumeMultiplier(),
                        leaf.pitchMultiplier(),
                        leaf.attenuationDistance(),
                        attempt,
                        leafFlags,
                        GameplaySignalFilter.isDenied(leaf.soundPath())
                ));
            }

            if (eventLeaves.isEmpty()) {
                continue;
            }
            activeEventKeys.add(eventKey);
            eventTotalWeights.put(eventKey, totalWeight);
            byte eFlags = 0;
            if (def.subtitle() != null && !def.subtitle().isEmpty()) {
                eFlags |= EsdxFormat.EVENT_HAS_SUBTITLE;
            }
            if (eventDenied) {
                eFlags |= EsdxFormat.EVENT_DENIED_GAMEPLAY;
            }
            if (stereoPresent) {
                eFlags |= EsdxFormat.EVENT_STEREO_PRESENT;
            }
            eventFlagsMap.put(eventKey, eFlags);
            resolvedLeaves.addAll(eventLeaves);
        }

        Set<String> usedWaveShas = new HashSet<>();
        Map<String, Boolean> waveDeniedMap = new HashMap<>();
        for (TempLeaf tl : resolvedLeaves) {
            usedWaveShas.add(tl.waveSha1());
            boolean evDenied = (eventFlagsMap.get(tl.eventKey()) & EsdxFormat.EVENT_DENIED_GAMEPLAY) != 0;
            if (!evDenied && !tl.pathDenied()) {
                waveDeniedMap.put(tl.waveSha1(), Boolean.FALSE);
            } else {
                waveDeniedMap.putIfAbsent(tl.waveSha1(), Boolean.TRUE);
            }
        }
        List<String> sortedWaves = new ArrayList<>(usedWaveShas);
        sortedWaves.sort(String::compareTo);

        Map<String, Integer> waveIdBySha = new HashMap<>(sortedWaves.size() * 2);
        for (int i = 0; i < sortedWaves.size(); i++) {
            waveIdBySha.put(sortedWaves.get(i), i);
        }

        int evCount = activeEventKeys.size();
        String[] eventKeysArr = activeEventKeys.toArray(String[]::new);
        int[] eventFirstLeaf = new int[evCount];
        int[] eventLeafCount = new int[evCount];
        int[] eventTotalWeight = new int[evCount];
        byte[] eventFlags = new byte[evCount];

        Map<String, Integer> eventIdByKey = new HashMap<>(evCount * 2);
        for (int i = 0; i < evCount; i++) {
            eventIdByKey.put(eventKeysArr[i], i);
            eventTotalWeight[i] = eventTotalWeights.get(eventKeysArr[i]);
            eventFlags[i] = eventFlagsMap.get(eventKeysArr[i]);
        }

        int lfCount = resolvedLeaves.size();
        int[] leafEventId = new int[lfCount];
        int[] leafWaveId = new int[lfCount];
        float[] leafVol = new float[lfCount];
        float[] leafPitch = new float[lfCount];
        int[] leafAtten = new int[lfCount];
        int[] leafAttempt = new int[lfCount];
        byte[] leafFlags = new byte[lfCount];

        int curEv = -1;
        for (int i = 0; i < lfCount; i++) {
            TempLeaf tl = resolvedLeaves.get(i);
            int eid = eventIdByKey.get(tl.eventKey());
            if (eid != curEv) {
                eventFirstLeaf[eid] = i;
                curEv = eid;
            }
            eventLeafCount[eid]++;
            leafEventId[i] = eid;
            leafWaveId[i] = waveIdBySha.get(tl.waveSha1());
            leafVol[i] = tl.volumeMultiplier();
            leafPitch[i] = tl.pitchMultiplier();
            leafAtten[i] = tl.attenuationDistance();
            leafAttempt[i] = tl.seedAttempt();
            leafFlags[i] = tl.flags();
        }

        int wvCount = sortedWaves.size();
        byte[] waveSha1 = new byte[wvCount * EsdxFormat.SHA1_BYTES];
        long[] waveBankOff = new long[wvCount];
        int[] waveBankLen = new int[wvCount];
        int[] waveRate = new int[wvCount];
        byte[] waveChannels = new byte[wvCount];
        int[] waveFrames = new int[wvCount];
        float[] wavePeak = new float[wvCount];
        float[] waveRmsDb = new float[wvCount];
        byte[] waveFlags = new byte[wvCount];

        byte[] descInv = new byte[wvCount * EsdxFormat.PITCH_INVARIANT_BYTES];
        float[] descCentroid = new float[wvCount];
        float[] descF0 = new float[wvCount];
        float[] descDurMs = new float[wvCount];
        float[] descAttackMs = new float[wvCount];
        float[] descT20Ms = new float[wvCount];
        byte[] descSpec = new byte[wvCount * EsdxFormat.SPECTRUM_BINS];
        byte[] descHead = new byte[wvCount * EsdxFormat.HEAD_ENV_BYTES];
        byte[] descFull = new byte[wvCount * EsdxFormat.FULL_ENV_POINTS];

        long bankCursor = EsdxFormat.ESWB_HEADER_BYTES;
        for (int w = 0; w < wvCount; w++) {
            String sha = sortedWaves.get(w);
            byte[] shaBytes = HexFormat.of().parseHex(sha);
            System.arraycopy(shaBytes, 0, waveSha1, w * EsdxFormat.SHA1_BYTES, EsdxFormat.SHA1_BYTES);

            int rawLen = waveByteLengths.get(sha);
            DecodedWaveMeta dec = waveMeta.get(sha);
            WaveDescriptorExtractor.ExtractedDescriptor desc = waveDescriptors.get(sha);

            waveBankOff[w] = bankCursor;
            waveBankLen[w] = rawLen;
            bankCursor += rawLen;

            waveRate[w] = dec.sampleRate();
            waveChannels[w] = (byte) Math.min(255, dec.channels());
            waveFrames[w] = dec.frameCount();
            wavePeak[w] = desc.peak();
            waveRmsDb[w] = desc.rmsDb();
            byte wFlags = 0;
            if (dec.channels() > 1) {
                wFlags |= EsdxFormat.WAVE_STEREO;
            }
            if (Boolean.TRUE.equals(waveDeniedMap.get(sha))) {
                wFlags |= EsdxFormat.WAVE_DENIED_GAMEPLAY;
            }
            waveFlags[w] = wFlags;

            System.arraycopy(desc.pitchInvariant32(), 0, descInv,
                    w * EsdxFormat.PITCH_INVARIANT_BYTES, EsdxFormat.PITCH_INVARIANT_BYTES);
            descCentroid[w] = desc.logCentroid();
            descF0[w] = desc.logF0();
            descDurMs[w] = desc.durationMs();
            descAttackMs[w] = desc.attackMs();
            descT20Ms[w] = desc.t20Ms();
            System.arraycopy(desc.spectrum64(), 0, descSpec,
                    w * EsdxFormat.SPECTRUM_BINS, EsdxFormat.SPECTRUM_BINS);
            System.arraycopy(desc.headEnv256(), 0, descHead,
                    w * EsdxFormat.HEAD_ENV_BYTES, EsdxFormat.HEAD_ENV_BYTES);
            System.arraycopy(desc.fullEnv32(), 0, descFull,
                    w * EsdxFormat.FULL_ENV_POINTS, EsdxFormat.FULL_ENV_POINTS);
        }

        EsdxIndex index = new EsdxIndex(
                spec.mcVersion(),
                spec.indexId(),
                spec.indexSha1(),
                EsdxFormat.ANALYZER_VERSION,
                spec.gainModel(),
                "",
                eventKeysArr,
                eventFirstLeaf,
                eventLeafCount,
                eventTotalWeight,
                eventFlags,
                leafEventId,
                leafWaveId,
                leafVol,
                leafPitch,
                leafAtten,
                leafAttempt,
                leafFlags,
                waveSha1,
                waveBankOff,
                waveBankLen,
                waveRate,
                waveChannels,
                waveFrames,
                wavePeak,
                waveRmsDb,
                waveFlags,
                descInv,
                descCentroid,
                descF0,
                descDurMs,
                descAttackMs,
                descT20Ms,
                descSpec,
                descHead,
                descFull
        );
        if (bundleAudio) {
            report.eswbBytes = WaveBankWriter.write(eswbOut, sortedWaves, waveRawBytes, bankCursor);
        } else {
            Files.deleteIfExists(eswbOut);
            report.eswbBytes = 0L;
        }
        EsdxWriter.write(index, esdxOut);

        report.eventCount = evCount;
        report.leafCount = lfCount;
        report.waveCount = wvCount;
        report.esdxBytes = Files.size(esdxOut);
        return report;
    }

    private static boolean isOutputUpToDate(Path esdxOut,
                                            Path eswbOut,
                                            boolean bundleAudio,
                                            VersionSpec spec) {
        if (!Files.isRegularFile(esdxOut)) {
            return false;
        }
        if (bundleAudio && !Files.isRegularFile(eswbOut)) {
            return false;
        }
        try {
            EsdxIndex existing = EsdxReader.read(esdxOut);
            return existing.analyzerVersion() == EsdxFormat.ANALYZER_VERSION
                    && existing.gainModel() == spec.gainModel()
                    && spec.mcVersion().equals(existing.mcVersion())
                    && spec.indexId().equals(existing.assetIndexId())
                    && spec.indexSha1().equalsIgnoreCase(existing.assetIndexSha1());
        } catch (Exception ignored) {
            return false;
        }
    }
}
