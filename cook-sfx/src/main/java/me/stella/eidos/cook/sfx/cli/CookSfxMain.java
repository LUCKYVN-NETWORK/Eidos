package me.stella.eidos.cook.sfx.cli;

import me.stella.eidos.cook.sfx.assets.MojangAssetFetcher;
import me.stella.eidos.cook.sfx.assets.VersionSpec;
import me.stella.eidos.cook.sfx.pipeline.VersionCookPipeline;

import java.net.http.HttpClient;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Objects;

/**
 * CLI entrypoint cooking per-version {@code vanilla.esdx} dictionary indexes
 * (and optional {@code vanilla.eswb} wave banks) from pinned Mojang asset manifests.
 */
public final class CookSfxMain {

    private CookSfxMain() {
    }

    public static void main(String[] args) throws Exception {
        run(CookSfxOptions.fromArgs(args));
    }

    /**
     * Executes the cook pipeline for all versions configured in {@code versions.properties}.
     */
    public static void run(CookSfxOptions options) throws Exception {
        Objects.requireNonNull(options, "options cannot be null");
        Path propsFile = options.cookDir().resolve("versions.properties");
        List<VersionSpec> specs = VersionSpec.loadAll(propsFile);
        if (!options.versionFilter().isEmpty()) {
            specs = specs.stream()
                    .filter(s -> s.mcVersion().equals(options.versionFilter()))
                    .toList();
            if (specs.isEmpty()) {
                throw new IllegalArgumentException(
                        "No configured version matched --version=" + options.versionFilter() + " in " + propsFile);
            }
        }
        if (specs.isEmpty()) {
            System.out.println("[cook-sfx] no versions configured; exiting");
            return;
        }

        List<Path> localAssetRoots = MojangAssetFetcher.discoverAssetRoots(options.explicitAssets());
        Path cacheAssetsRoot = options.cookDir().resolve(".cache").resolve("assets");

        HttpClient http = null;
        try {
            if (options.fetch()) {
                http = HttpClient.newBuilder()
                        .connectTimeout(Duration.ofSeconds(10))
                        .followRedirects(HttpClient.Redirect.NORMAL)
                        .build();
            }
            for (VersionSpec spec : specs) {
                CookReport report = VersionCookPipeline.cookIfNeeded(
                        spec, options, localAssetRoots, cacheAssetsRoot, http);
                if (report != null) {
                    Path esdxOut = options.cookDir().resolve("out").resolve(spec.mcVersion()).resolve("vanilla.esdx");
                    report.printSummary(spec.mcVersion(), options.cookDir(), esdxOut, options.bundleAudio());
                    if (options.report()) {
                        report.printReport(spec.mcVersion());
                    }
                }
            }
        } finally {
            if (http != null) {
                http.close();
            }
        }
    }
}
