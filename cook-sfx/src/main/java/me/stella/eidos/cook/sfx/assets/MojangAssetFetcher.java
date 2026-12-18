package me.stella.eidos.cook.sfx.assets;

import org.jetbrains.annotations.Nullable;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Objects;

/**
 * Local-first resolver for Minecraft client asset indexes and SHA-1 objects, with opt-in CDN fetch
 * and SHA-1 verification prior to atomic cache writes.
 */
public final class MojangAssetFetcher {

    private static final String PISTON_META_PACKAGES = "https://piston-meta.mojang.com/v1/packages";
    private static final String MINECRAFT_RESOURCES = "https://resources.download.minecraft.net";

    private MojangAssetFetcher() {
    }

    /**
     * Collects candidate local Minecraft asset root directories in priority order.
     */
    public static List<Path> discoverAssetRoots(String explicit) {
        List<Path> roots = new ArrayList<>();
        if (explicit != null && !explicit.isBlank()) {
            roots.add(Path.of(explicit).toAbsolutePath().normalize());
        }
        String appData = System.getenv("APPDATA");
        if (appData != null && !appData.isBlank()) {
            roots.add(Path.of(appData, ".minecraft", "assets").toAbsolutePath().normalize());
        }
        String userHome = System.getProperty("user.home", "");
        if (!userHome.isBlank()) {
            roots.add(Path.of(userHome, ".minecraft", "assets").toAbsolutePath().normalize());
            roots.add(Path.of(userHome, "Library", "Application Support", "minecraft", "assets")
                    .toAbsolutePath().normalize());
        }
        return roots;
    }

    /**
     * Loads the SHA-1 verified asset index JSON from local roots, cache, or Mojang metadata CDN if {@code fetch}
     * is enabled; returns {@code null} when offline and absent locally.
     */
    public static @Nullable byte[] resolveAssetIndexBytes(List<Path> localRoots,
                                                          Path cacheRoot,
                                                          String indexId,
                                                          String indexSha1,
                                                          boolean fetch,
                                                          @Nullable HttpClient http) throws IOException, InterruptedException {
        Objects.requireNonNull(localRoots, "localRoots cannot be null");
        Objects.requireNonNull(cacheRoot, "cacheRoot cannot be null");
        for (Path root : localRoots) {
            Path candidate = root.resolve("indexes").resolve(indexId + ".json");
            if (Files.isRegularFile(candidate)) {
                byte[] data = Files.readAllBytes(candidate);
                if (sha1Hex(data).equalsIgnoreCase(indexSha1)) {
                    return data;
                }
            }
        }
        Path cached = cacheRoot.resolve("indexes").resolve(indexId + ".json");
        if (Files.isRegularFile(cached)) {
            byte[] data = Files.readAllBytes(cached);
            if (sha1Hex(data).equalsIgnoreCase(indexSha1)) {
                return data;
            }
        }
        if (!fetch || http == null) {
            return null;
        }
        String url = PISTON_META_PACKAGES + "/" + indexSha1 + "/" + indexId + ".json";
        byte[] downloaded = httpGet(http, url);
        if (!sha1Hex(downloaded).equalsIgnoreCase(indexSha1)) {
            throw new IllegalStateException("Asset index SHA-1 mismatch from " + url);
        }
        writeAtomic(cached, downloaded);
        return downloaded;
    }

    /**
     * Loads one SHA-1 verified asset object from local roots, cache, or Mojang CDN if {@code fetch} is enabled.
     */
    public static @Nullable byte[] resolveObjectBytes(String sha1Hex,
                                                      List<Path> localRoots,
                                                      Path cacheRoot,
                                                      boolean fetch,
                                                      @Nullable HttpClient http) throws IOException, InterruptedException {
        Objects.requireNonNull(sha1Hex, "sha1Hex cannot be null");
        String sub = sha1Hex.substring(0, 2);
        for (Path root : localRoots) {
            Path candidate = root.resolve("objects").resolve(sub).resolve(sha1Hex);
            if (Files.isRegularFile(candidate)) {
                byte[] data = Files.readAllBytes(candidate);
                if (sha1Hex(data).equalsIgnoreCase(sha1Hex)) {
                    return data;
                }
            }
        }
        Path cached = cacheRoot.resolve("objects").resolve(sub).resolve(sha1Hex);
        if (Files.isRegularFile(cached)) {
            byte[] data = Files.readAllBytes(cached);
            if (sha1Hex(data).equalsIgnoreCase(sha1Hex)) {
                return data;
            }
        }
        if (!fetch || http == null) {
            return null;
        }
        String url = MINECRAFT_RESOURCES + "/" + sub + "/" + sha1Hex;
        byte[] downloaded = httpGet(http, url);
        if (!sha1Hex(downloaded).equalsIgnoreCase(sha1Hex)) {
            throw new IllegalStateException("Asset object SHA-1 mismatch from " + url);
        }
        writeAtomic(cached, downloaded);
        return downloaded;
    }

    /**
     * Atomically writes {@code data} to {@code target} via a sibling {@code .tmp} file.
     */
    public static void writeAtomic(Path target, byte[] data) throws IOException {
        Path parent = target.toAbsolutePath().getParent();
        if (parent != null) {
            Files.createDirectories(parent);
        }
        Path tmp = target.resolveSibling(target.getFileName().toString() + ".tmp");
        try {
            Files.write(tmp, data);
            try {
                Files.move(tmp, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } catch (AtomicMoveNotSupportedException ignored) {
                Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING);
            }
        } finally {
            Files.deleteIfExists(tmp);
        }
    }

    private static final int HTTP_MAX_ATTEMPTS = 3;
    private static final long HTTP_INITIAL_BACKOFF_MILLIS = 250L;

    private static byte[] httpGet(HttpClient http, String url) throws IOException, InterruptedException {
        IOException lastFailure = null;
        for (int attempt = 1; attempt <= HTTP_MAX_ATTEMPTS; attempt++) {
            HttpRequest req = HttpRequest.newBuilder(URI.create(url))
                    .timeout(Duration.ofSeconds(15))
                    .GET()
                    .build();
            try {
                HttpResponse<byte[]> resp = http.send(req, HttpResponse.BodyHandlers.ofByteArray());
                int status = resp.statusCode();
                if (status == 200) {
                    return resp.body();
                }
                IOException httpEx = new IOException("HTTP " + status + " fetching " + url);
                boolean retryable = status == 429 || status >= 500;
                if (!retryable || attempt == HTTP_MAX_ATTEMPTS) {
                    throw httpEx;
                }
                lastFailure = httpEx;
            } catch (IOException ex) {
                if (attempt == HTTP_MAX_ATTEMPTS) {
                    throw ex;
                }
                lastFailure = ex;
            }
            Thread.sleep(HTTP_INITIAL_BACKOFF_MILLIS * attempt);
        }
        throw lastFailure != null ? lastFailure : new IOException("Failed fetching " + url);
    }

    private static String sha1Hex(byte[] data) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-1").digest(data));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-1 unavailable", e);
        }
    }
}
