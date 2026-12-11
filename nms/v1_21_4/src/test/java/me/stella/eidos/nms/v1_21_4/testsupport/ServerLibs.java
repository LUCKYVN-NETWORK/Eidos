package me.stella.eidos.nms.v1_21_4.testsupport;

import org.junit.jupiter.api.Assumptions;

import java.nio.file.Files;
import java.nio.file.Path;

/**
 * The real-packet tests boot the server's registries, which needs the server runtime libraries that are not part
 * of the build. They are assembled in {@code libs/nms/test-libs} (see docs/NMS_LAYERING.md); without
 * {@code _classpath.jar} the tests are skipped so the normal offline build passes on any machine.
 */
public final class ServerLibs {

    private static boolean booted;

    private ServerLibs() {
    }

    /** Skips the calling test or class when the server runtime libraries are not assembled. */
    public static void assumeAvailable() {
        boolean found = hasJar(System.getProperty("eidos.nms.testlibs"))
                || hasJar(System.getProperty("eidos.nms.testlibs.legacy"));
        Assumptions.assumeTrue(found,
                "server runtime libraries missing: assemble libs/nms/test-libs-1.21.4/_classpath.jar (docs/NMS_LAYERING.md)");
    }

    private static boolean hasJar(String configured) {
        if (configured == null || configured.isBlank()) {
            return false;
        }
        return Files.isRegularFile(Path.of(configured));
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
