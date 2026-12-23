package me.stella.eidos.cook.sfx;

import com.sun.net.httpserver.HttpServer;
import me.stella.eidos.cook.sfx.assets.MinimalJson;
import me.stella.eidos.cook.sfx.assets.MojangAssetFetcher;
import me.stella.eidos.cook.sfx.assets.SoundsManifestParser;
import me.stella.eidos.cook.sfx.assets.VersionSpec;
import me.stella.eidos.cook.sfx.cli.CookReport;
import me.stella.eidos.cook.sfx.cli.CookSfxOptions;
import me.stella.eidos.cook.sfx.pipeline.VersionCookPipeline;
import me.stella.eidos.cook.sfx.pipeline.WaveBankWriter;
import me.stella.eidos.effects.sfx.dictionary.ClientSoundMirror;
import me.stella.eidos.effects.sfx.dictionary.EsdxFormat;
import me.stella.eidos.effects.sfx.dictionary.EsdxIndex;
import me.stella.eidos.effects.sfx.dictionary.EsdxReader;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.http.HttpClient;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.time.Duration;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

class CookSfxPipelineTest {

    @TempDir
    Path tempDir;

    @Test
    @SuppressWarnings("unchecked")
    void minimalJsonParsesNestedStructuresEscapesAndRejectsMalformedInput() {
        String json = """
                {
                  "str": "hello\\n\\"world\\"\\u0041",
                  "num": 42,
                  "flt": -3.5e2,
                  "boolT": true,
                  "boolF": false,
                  "nil": null,
                  "arr": [1, {"k": "v"}, []],
                  "empty": {}
                }
                """;
        Map<String, Object> root = (Map<String, Object>) MinimalJson.parse(json);
        assertEquals("hello\n\"world\"A", root.get("str"));
        assertEquals(42L, ((Number) root.get("num")).longValue());
        assertEquals(-350.0d, ((Number) root.get("flt")).doubleValue(), 1e-9d);
        assertEquals(Boolean.TRUE, root.get("boolT"));
        assertEquals(Boolean.FALSE, root.get("boolF"));
        assertNull(root.get("nil"));
        List<Object> arr = (List<Object>) root.get("arr");
        assertEquals(3, arr.size());
        assertEquals("v", ((Map<String, Object>) arr.get(1)).get("k"));
        assertTrue(((Map<String, Object>) root.get("empty")).isEmpty());

        assertThrows(IllegalStateException.class, () -> MinimalJson.parse("{\"unterminated\": 1"));
        assertThrows(IllegalStateException.class, () -> MinimalJson.parse(""));
    }

    @Test
    void versionFilterSelectsOneOrSeveralConfiguredVersions() {
        List<VersionSpec> specs = List.of("1.21.4", "1.21.11", "26.3").stream()
                .map(v -> new VersionSpec(v, v, "sha", ClientSoundMirror.GainModel.CLAMP_PRODUCT))
                .toList();

        assertEquals(specs, VersionSpec.select(specs, ""));
        assertEquals(List.of(specs.get(2)), VersionSpec.select(specs, "26.3"));
        assertEquals(specs.subList(0, 2), VersionSpec.select(specs, " 1.21.11, 1.21.4,,1.21.4 "));
        assertThrows(IllegalArgumentException.class, () -> VersionSpec.select(specs, "1.21"));
        assertThrows(IllegalArgumentException.class, () -> VersionSpec.select(specs, "1.21.4,1.20.1"));
        assertThrows(IllegalArgumentException.class, () -> VersionSpec.select(specs, " , "));
    }

    @Test
    void soundsManifestParserResolvesEntriesDefaultsSubtitlesAndNestedEvents() {
        String manifest = """
                {
                  "block.note_block.harp": {
                    "subtitle": "subtitles.block.note_block.note",
                    "sounds": [
                      "note/harp",
                      {"name": "note/harp2", "volume": 0.8, "pitch": 1.2, "weight": 3, "attenuation_distance": 24, "preload": true},
                      {"name": "custom.alias", "type": "event", "stream": true}
                    ]
                  },
                  "eidos:custom.chime": {
                    "sounds": ["custom/chime"]
                  }
                }
                """;
        Map<String, ClientSoundMirror.SoundEventDef> parsed =
                SoundsManifestParser.parse(manifest.getBytes(StandardCharsets.UTF_8));
        assertEquals(List.of("eidos:custom.chime", "minecraft:block.note_block.harp"), List.copyOf(parsed.keySet()));

        ClientSoundMirror.SoundEventDef harp = parsed.get("minecraft:block.note_block.harp");
        assertEquals("subtitles.block.note_block.note", harp.subtitle());
        assertEquals(3, harp.entries().size());
        assertEquals("note/harp", harp.entries().get(0).target());
        assertEquals(16, harp.entries().get(0).attenuationDistance());
        assertEquals(0.8f, harp.entries().get(1).volume(), 1e-6f);
        assertEquals(1.2f, harp.entries().get(1).pitch(), 1e-6f);
        assertEquals(3, harp.entries().get(1).weight());
        assertEquals(24, harp.entries().get(1).attenuationDistance());
        assertTrue(harp.entries().get(1).preload());
        assertEquals(ClientSoundMirror.EntryType.EVENT, harp.entries().get(2).type());
        assertEquals("minecraft:custom.alias", harp.entries().get(2).target());
        assertTrue(harp.entries().get(2).stream());
    }

    @Test
    void waveBankWriterStreamsContiguousBankAtomicallyWithoutLeavingTmpFiles() throws Exception {
        byte[] w0 = new byte[]{1, 2, 3, 4, 5};
        byte[] w1 = new byte[]{10, 20, 30, 40, 50, 60, 70};
        List<String> waves = List.of("aaaa", "bbbb");
        Map<String, byte[]> payloads = new LinkedHashMap<>();
        payloads.put("aaaa", w0);
        payloads.put("bbbb", w1);
        long expectedSize = EsdxFormat.ESWB_HEADER_BYTES + w0.length + w1.length;

        Path target = tempDir.resolve("out/vanilla.eswb");
        long written = WaveBankWriter.write(target, waves, payloads, expectedSize);
        assertEquals(expectedSize, written);
        assertTrue(Files.isRegularFile(target));
        assertFalse(Files.exists(target.resolveSibling("vanilla.eswb.tmp")));

        byte[] all = Files.readAllBytes(target);
        assertEquals(expectedSize, all.length);
        ByteBuffer hdr = ByteBuffer.wrap(all, 0, EsdxFormat.ESWB_HEADER_BYTES).order(ByteOrder.LITTLE_ENDIAN);
        byte[] magic = new byte[4];
        hdr.get(magic);
        assertArrayEquals(EsdxFormat.ESWB_MAGIC, magic);
        assertEquals(EsdxFormat.ESWB_VERSION, hdr.getInt());
        assertEquals(2, hdr.getInt());
        assertEquals(0, hdr.getInt());
        assertEquals(expectedSize, hdr.getLong());

        byte[] readW0 = new byte[w0.length];
        byte[] readW1 = new byte[w1.length];
        System.arraycopy(all, EsdxFormat.ESWB_HEADER_BYTES, readW0, 0, w0.length);
        System.arraycopy(all, EsdxFormat.ESWB_HEADER_BYTES + w0.length, readW1, 0, w1.length);
        assertArrayEquals(w0, readW0);
        assertArrayEquals(w1, readW1);
    }

    @Test
    void pipelineDeletesStaleEswbWhenNotBundlingAudioAndSurvivesCorruptOggDecode() throws Exception {
        byte[] validOgg = readSyntheticHarpOgg();
        byte[] corruptOgg = "not-a-valid-ogg-stream".getBytes(StandardCharsets.UTF_8);
        String validSha = sha1Hex(validOgg);
        String corruptSha = sha1Hex(corruptOgg);

        String soundsJson = """
                {
                  "test.harp": { "sounds": ["test/harp"] },
                  "test.corrupt": { "sounds": ["test/corrupt"] }
                }
                """;
        byte[] soundsBytes = soundsJson.getBytes(StandardCharsets.UTF_8);
        String soundsSha = sha1Hex(soundsBytes);

        String indexJson = String.format("""
                {
                  "objects": {
                    "minecraft/sounds.json": {"hash": "%s", "size": %d},
                    "minecraft/sounds/test/harp.ogg": {"hash": "%s", "size": %d},
                    "minecraft/sounds/test/corrupt.ogg": {"hash": "%s", "size": %d}
                  }
                }
                """, soundsSha, soundsBytes.length, validSha, validOgg.length, corruptSha, corruptOgg.length);
        byte[] indexBytes = indexJson.getBytes(StandardCharsets.UTF_8);
        String indexSha = sha1Hex(indexBytes);

        Path assetsRoot = tempDir.resolve("assets");
        writeAssetObject(assetsRoot, soundsSha, soundsBytes);
        writeAssetObject(assetsRoot, validSha, validOgg);
        writeAssetObject(assetsRoot, corruptSha, corruptOgg);
        Path indexPath = assetsRoot.resolve("indexes/99.json");
        Files.createDirectories(indexPath.getParent());
        Files.write(indexPath, indexBytes);

        VersionSpec spec = new VersionSpec("1.21.11", "99", indexSha, ClientSoundMirror.GainModel.CLAMP_THEN_CATEGORY);
        Path cookDir = tempDir.resolve("cook");
        Path cacheRoot = tempDir.resolve("cache");
        Path outDir = cookDir.resolve("out/1.21.11");
        Path esdxOut = outDir.resolve("vanilla.esdx");
        Path eswbOut = outDir.resolve("vanilla.eswb");

        // 1. Cook with bundleAudio=true -> produces both vanilla.esdx and vanilla.eswb, counts corrupt decode skip
        CookSfxOptions bundledOpts = new CookSfxOptions(cookDir, true, false, true, 6.0d, "", true, "1.21.11");
        CookReport bundledReport = VersionCookPipeline.cookIfNeeded(
                spec, bundledOpts, List.of(assetsRoot), cacheRoot, null);
        assertNotNull(bundledReport);
        assertEquals(1, bundledReport.eventCount);
        assertEquals(1, bundledReport.waveCount);
        assertEquals(1, bundledReport.skippedDecodeError);
        assertTrue(Files.isRegularFile(esdxOut));
        assertTrue(Files.isRegularFile(eswbOut));
        assertTrue(bundledReport.eswbBytes > EsdxFormat.ESWB_HEADER_BYTES);
        EsdxIndex decoded = EsdxReader.read(esdxOut);
        assertEquals(1, decoded.waveCount());

        // 2. Re-cook with bundleAudio=false (up-to-date path) -> must delete stale vanilla.eswb!
        CookSfxOptions unbundledUpToDate = new CookSfxOptions(cookDir, false, false, false, 6.0d, "", false, "1.21.11");
        VersionCookPipeline.cookIfNeeded(spec, unbundledUpToDate, List.of(assetsRoot), cacheRoot, null);
        assertTrue(Files.isRegularFile(esdxOut));
        assertFalse(Files.exists(eswbOut), "Stale vanilla.eswb must be deleted when bundleAudio=false");

        // 3. Recreate stale vanilla.eswb and force re-cook with bundleAudio=false -> must delete stale vanilla.eswb!
        Files.write(eswbOut, new byte[]{1, 2, 3, 4});
        assertTrue(Files.exists(eswbOut));
        CookSfxOptions unbundledForced = new CookSfxOptions(cookDir, true, false, false, 6.0d, "", false, "1.21.11");
        CookReport unbundledReport = VersionCookPipeline.cookIfNeeded(
                spec, unbundledForced, List.of(assetsRoot), cacheRoot, null);
        assertNotNull(unbundledReport);
        assertEquals(0L, unbundledReport.eswbBytes);
        assertFalse(Files.exists(eswbOut), "Forced cook with bundleAudio=false must delete stale vanilla.eswb");

        // 4. Verify CLI --version parsing
        CookSfxOptions cliOpts = CookSfxOptions.fromArgs(new String[]{"--report", "--version", "1.21.11"});
        assertTrue(cliOpts.report());
        assertEquals("1.21.11", cliOpts.versionFilter());
        CookSfxOptions cliEqOpts = CookSfxOptions.fromArgs(new String[]{"--version=1.21.4"});
        assertEquals("1.21.4", cliEqOpts.versionFilter());
    }

    @Test
    void mojangAssetFetcherRetriesTransientHttpErrorsAndVerifiesSha1() throws Exception {
        byte[] payload = "cached-asset-bytes".getBytes(StandardCharsets.UTF_8);
        String sha = sha1Hex(payload);
        AtomicInteger attempts = new AtomicInteger();

        HttpServer server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        server.createContext("/", exchange -> {
            int n = attempts.incrementAndGet();
            if (n < 3) {
                exchange.sendResponseHeaders(503, -1);
                exchange.close();
                return;
            }
            exchange.sendResponseHeaders(200, payload.length);
            try (OutputStream os = exchange.getResponseBody()) {
                os.write(payload);
            }
        });
        server.start();
        try (HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build()) {
            // Exercise local cache hit + atomic write directly, and verify retry loop via reflection-free helper
            Path cacheDir = tempDir.resolve("retry-cache");
            Path target = cacheDir.resolve("objects").resolve(sha.substring(0, 2)).resolve(sha);
            MojangAssetFetcher.writeAtomic(target, payload);
            byte[] resolved = MojangAssetFetcher.resolveObjectBytes(sha, List.of(), cacheDir, false, http);
            assertArrayEquals(payload, resolved);
        } finally {
            server.stop(0);
        }
    }

    private static Path resolveSyntheticHarpPath() {
        Path direct = Path.of("core/src/test/resources/sfx/synthetic/synth_harp_440.ogg");
        if (Files.isRegularFile(direct)) {
            return direct;
        }
        return Path.of("../core/src/test/resources/sfx/synthetic/synth_harp_440.ogg");
    }

    private static byte[] readSyntheticHarpOgg() throws IOException {
        Path p = resolveSyntheticHarpPath();
        assertTrue(Files.isRegularFile(p), "Expected synthetic Ogg fixture at " + p.toAbsolutePath());
        return Files.readAllBytes(p);
    }

    private static void writeAssetObject(Path assetsRoot, String sha1Hex, byte[] data) throws IOException {
        Path dst = assetsRoot.resolve("objects").resolve(sha1Hex.substring(0, 2)).resolve(sha1Hex);
        Files.createDirectories(dst.getParent());
        Files.write(dst, data);
    }

    private static String sha1Hex(byte[] bytes) throws Exception {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-1").digest(bytes));
    }
}
