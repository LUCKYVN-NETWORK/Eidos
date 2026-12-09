package me.stella.eidos.platform.bridge;

import org.bukkit.Server;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.logging.Logger;

/**
 * Resolves and binds the appropriate {@link PlatformBridge} for the running Minecraft &amp; Paper/Folia version.
 * A bridge is a candidate when the server's version key lies in its {@code [key, maxKey]} range; candidates
 * are tried newest first, each after {@link PlatformBridge#verifyCompatibility()}.
 */
public final class PlatformBridgeLoader {

    /**
     * @param key    lowest server version key the bridge supports, e.g. {@code 2104} for 1.21.4
     * @param maxKey highest server version key the bridge supports, inclusive
     */
    public record AdapterDescriptor(int major, int minor, int key, int maxKey, boolean folia, String className) {

        public AdapterDescriptor {
            if (maxKey < key) {
                throw new IllegalArgumentException("maxKey " + maxKey + " is below key " + key);
            }
        }

        /** A bridge accepting every server version from {@code key} upward within the version line. */
        public AdapterDescriptor(int major, int minor, int key, boolean folia, String className) {
            this(major, minor, key, Integer.MAX_VALUE, folia, className);
        }

        public AdapterDescriptor(int major, int minor, int key, String className) {
            this(major, minor, key, Integer.MAX_VALUE, false, className);
        }

        boolean accepts(int serverKey) {
            return serverKey >= key && serverKey <= maxKey;
        }
    }

    private static final List<AdapterDescriptor> DEFAULT_ADAPTERS = List.of(
            // Newest bridge stays open so a later 1.21.x hotfix still binds, guarded by verifyCompatibility().
            new AdapterDescriptor(1, 21, 2111, Integer.MAX_VALUE, false, "me.stella.eidos.nms.v1_21_11.PaperBridge2111"),
            // 1.21.5+ changed packet and metadata signatures that only fail when first used, not at enable.
            new AdapterDescriptor(1, 21, 2104, 2104, false, "me.stella.eidos.nms.v1_21_4.PaperBridge2104")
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
                    + " (key=" + version.key() + ", folia=" + version.folia() + "); no compatible Eidos NMS bridge found."
                    + " Supported version keys: " + describeRanges(adapters) + ".");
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
                    && adapter.accepts(version.key())) {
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

    private static String describeRanges(List<AdapterDescriptor> adapters) {
        StringBuilder out = new StringBuilder();
        for (AdapterDescriptor adapter : adapters) {
            if (!out.isEmpty()) {
                out.append(", ");
            }
            out.append(adapter.key());
            if (adapter.maxKey() == Integer.MAX_VALUE) {
                out.append('+');
            } else if (adapter.maxKey() != adapter.key()) {
                out.append('-').append(adapter.maxKey());
            }
            if (adapter.folia()) {
                out.append(" (folia)");
            }
        }
        return out.toString();
    }

    public static List<AdapterDescriptor> defaultAdapters() {
        return DEFAULT_ADAPTERS;
    }
}
