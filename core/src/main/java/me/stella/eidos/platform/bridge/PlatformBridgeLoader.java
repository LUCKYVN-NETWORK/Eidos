package me.stella.eidos.platform.bridge;

import org.bukkit.Server;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.logging.Logger;

/**
 * Resolves and binds the appropriate {@link PlatformBridge} for the running Minecraft &amp; Paper/Folia version.
 * Supports exact version matches and newest-compatible fallback within the same major.minor line.
 */
public final class PlatformBridgeLoader {

    public record AdapterDescriptor(int major, int minor, int key, boolean folia, String className) {
        public AdapterDescriptor(int major, int minor, int key, String className) {
            this(major, minor, key, false, className);
        }
    }

    private static final List<AdapterDescriptor> DEFAULT_ADAPTERS = List.of(
            new AdapterDescriptor(1, 21, 2111, true, "me.stella.eidos.nms.v1_21_11_folia.PaperBridge2111Folia"),
            new AdapterDescriptor(1, 21, 2111, false, "me.stella.eidos.nms.v1_21_11.PaperBridge2111"),
            new AdapterDescriptor(1, 21, 2108, false, "me.stella.eidos.nms.v1_21_8.PaperBridge2108"),
            new AdapterDescriptor(1, 21, 2104, false, "me.stella.eidos.nms.v1_21_4.PaperBridge2104")
    );

    private PlatformBridgeLoader() {
    }

    public static PlatformBridge bind(Server server, ClassLoader classLoader, Logger logger) {
        Objects.requireNonNull(server, "server cannot be null");
        PlatformVersion version = PlatformVersion.parse(server.getBukkitVersion(), PlatformVersion.detectFolia());
        return bind(version, classLoader, logger, DEFAULT_ADAPTERS);
    }

    public static PlatformBridge bind(PlatformVersion version,
                                      ClassLoader classLoader,
                                      Logger logger,
                                      List<AdapterDescriptor> adapters) {
        Objects.requireNonNull(version, "version cannot be null");
        Objects.requireNonNull(classLoader, "classLoader cannot be null");
        Objects.requireNonNull(logger, "logger cannot be null");
        Objects.requireNonNull(adapters, "adapters cannot be null");

        List<AdapterDescriptor> candidates = resolveCandidates(version, adapters);
        if (candidates.isEmpty()) {
            throw new IllegalStateException("Unsupported Minecraft version " + version.versionString()
                    + " (key=" + version.key() + ", folia=" + version.folia() + "); no compatible Eidos NMS bridge found.");
        }

        Throwable lastError = null;
        for (AdapterDescriptor candidate : candidates) {
            try {
                Class<?> clazz = Class.forName(candidate.className(), true, classLoader);
                PlatformBridge bridge = (PlatformBridge) clazz.getConstructor().newInstance();
                bridge.verifyCompatibility();
                if (candidate.key() != version.key() || candidate.folia() != version.folia()) {
                    logger.warning("[Eidos] No exact NMS bridge for " + version.versionString()
                            + " (folia=" + version.folia() + "); running with compatible fallback bridge "
                            + bridge.targetVersion() + " (" + candidate.className() + ").");
                }
                return bridge;
            } catch (ClassNotFoundException ex) {
                lastError = ex;
            } catch (Throwable ex) {
                lastError = ex;
                logger.warning("[Eidos] Bridge candidate " + candidate.className()
                        + " failed compatibility probe: " + ex.getMessage());
            }
        }

        throw new IllegalStateException(
                "Failed to bind any compatible Eidos NMS bridge for Minecraft " + version.versionString(),
                lastError
        );
    }

    public static List<AdapterDescriptor> resolveCandidates(PlatformVersion version,
                                                          List<AdapterDescriptor> adapters) {
        List<AdapterDescriptor> sameLine = new ArrayList<>();
        for (AdapterDescriptor adapter : adapters) {
            if (adapter.major() == version.major()
                    && adapter.minor() == version.minor()
                    && adapter.key() <= version.key()) {
                if (version.folia() || !adapter.folia()) {
                    sameLine.add(adapter);
                }
            }
        }
        sameLine.sort(Comparator
                .comparing((AdapterDescriptor d) -> version.folia() && d.folia()).reversed()
                .thenComparing(Comparator.comparingInt(AdapterDescriptor::key).reversed()));
        return sameLine;
    }

    public static List<AdapterDescriptor> defaultAdapters() {
        return DEFAULT_ADAPTERS;
    }
}
