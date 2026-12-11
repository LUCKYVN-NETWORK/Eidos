package me.stella.eidos.nms.v1_21_11.testsupport;

import org.junit.jupiter.api.Assumptions;

import java.nio.file.Files;
import java.nio.file.Path;

/**
 * The real-packet tests boot the server's registries, which needs the server runtime libraries that are not part
 * of the build. They are assembled in {@code libs/nms/test-libs-1.21.11} (see docs/NMS_LAYERING.md); without
 * {@code _classpath.jar} the tests are skipped so the normal offline build passes on any machine.
 */
public final class ServerLibs {

    private static boolean booted;

    private ServerLibs() {
    }

    /** Skips the calling test or class when the server runtime libraries are not assembled. */
    public static void assumeAvailable() {
        String configured = System.getProperty("eidos.nms.testlibs");
        Path jar = configured == null || configured.isBlank() ? null : Path.of(configured);
        Assumptions.assumeTrue(jar != null && Files.isRegularFile(jar),
                "server runtime libraries missing: assemble libs/nms/test-libs-1.21.11/_classpath.jar (docs/NMS_LAYERING.md)");
    }

    /** Boots the server's registries once per JVM. */
    public static synchronized void bootRegistries() {
        if (!booted) {
            net.minecraft.SharedConstants.tryDetectVersion();
            net.minecraft.server.Bootstrap.bootStrap();
            booted = true;
        }
    }
}
