package me.stella.eidos.platform.bridge;

import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.Nullable;

import java.io.IOException;
import java.io.InputStream;
import java.util.Objects;

/**
 * Engine-only resource provider supplying per-version vanilla SFX dictionary indexes and optional bundled
 * wave banks isolated per NMS adapter module.
 */
@ApiStatus.Internal
public interface SoundAssetSource {

    /**
     * Empty asset source used when a bridge does not bundle a vanilla SFX dictionary.
     */
    SoundAssetSource NONE = new SoundAssetSource() {
        @Override
        public String mcVersion() {
            return "none";
        }

        @Override
        public boolean isAvailable() {
            return false;
        }

        @Override
        public @Nullable InputStream openIndex() {
            return null;
        }

        @Override
        public @Nullable InputStream openBundledBank() {
            return null;
        }

        @Override
        public String toString() {
            return "SoundAssetSource[NONE]";
        }
    };

    /**
     * @return target Minecraft version string (for example {@code "1.21.11"}) or {@code "none"}
     */
    String mcVersion();

    /**
     * @return {@code true} if the derived dictionary index resource can be opened
     */
    boolean isAvailable();

    /**
     * Opens the derived dictionary index stream, or {@code null} when unavailable.
     *
     * @return an unbuffered stream over the index payload, or {@code null}
     * @throws IOException if the underlying resource fails to open
     */
    @Nullable InputStream openIndex() throws IOException;

    /**
     * Opens the optional bundled Ogg wave bank stream, or {@code null} when not bundled.
     *
     * @return an unbuffered stream over the wave bank payload, or {@code null}
     * @throws IOException if the underlying resource fails to open
     */
    @Nullable InputStream openBundledBank() throws IOException;

    /**
     * Creates a classpath-backed source anchored to a version bridge class.
     *
     * @param anchor        class whose package and classloader locate the resources, not null
     * @param mcVersion     Minecraft version label, not null
     * @param indexResource resource path relative to {@code anchor} for the dictionary index, not null
     * @param bankResource  resource path relative to {@code anchor} for the optional wave bank, not null
     * @return classpath-backed asset source
     */
    static SoundAssetSource classpath(Class<?> anchor,
                                      String mcVersion,
                                      String indexResource,
                                      String bankResource) {
        Objects.requireNonNull(anchor, "anchor cannot be null");
        Objects.requireNonNull(mcVersion, "mcVersion cannot be null");
        Objects.requireNonNull(indexResource, "indexResource cannot be null");
        Objects.requireNonNull(bankResource, "bankResource cannot be null");
        return new SoundAssetSource() {
            @Override
            public String mcVersion() {
                return mcVersion;
            }

            @Override
            public boolean isAvailable() {
                return anchor.getResource(indexResource) != null;
            }

            @Override
            public @Nullable InputStream openIndex() {
                return anchor.getResourceAsStream(indexResource);
            }

            @Override
            public @Nullable InputStream openBundledBank() {
                return anchor.getResourceAsStream(bankResource);
            }

            @Override
            public String toString() {
                return "SoundAssetSource[mcVersion=" + mcVersion + ", index=" + indexResource + ']';
            }
        };
    }
}
