package me.stella.eidos.platform;

import me.stella.eidos.testsupport.FakePlatformBridge;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.*;

class PlatformVersionAndLoaderTest {

    @Test
    void parsesStandardAndCompactBukkitVersions() {
        PlatformVersion v2104 = PlatformVersion.parse("1.21.4-R0.1-SNAPSHOT", false);
        assertEquals(1, v2104.major());
        assertEquals(21, v2104.minor());
        assertEquals(4, v2104.patch());
        assertEquals(2104, v2104.key());

        PlatformVersion v2111 = PlatformVersion.parse("1.21.11-R0.1-SNAPSHOT", true);
        assertEquals(2111, v2111.key());
        assertTrue(v2111.folia());

        PlatformVersion v2100 = PlatformVersion.parse("1.21", false);
        assertEquals(2100, v2100.key());
    }

    @Test
    void rejectsMalformedVersions() {
        assertThrows(IllegalArgumentException.class, () -> PlatformVersion.parse("invalid", false));
        assertThrows(IllegalArgumentException.class, () -> PlatformVersion.parse("1.xx.4-R0.1", false));
    }

    @Test
    void resolvesExactAndCompatibleFallbackCandidatesInDescendingOrder() {
        List<PlatformBridgeLoader.AdapterDescriptor> defaults = PlatformBridgeLoader.defaultAdapters();

        List<PlatformBridgeLoader.AdapterDescriptor> exact2108 = PlatformBridgeLoader.resolveCandidates(
                PlatformVersion.parse("1.21.8-R0.1-SNAPSHOT", false), defaults
        );
        assertEquals(List.of(2108, 2104), exact2108.stream().map(PlatformBridgeLoader.AdapterDescriptor::key).toList());

        List<PlatformBridgeLoader.AdapterDescriptor> fallback2110 = PlatformBridgeLoader.resolveCandidates(
                PlatformVersion.parse("1.21.10-R0.1-SNAPSHOT", false), defaults
        );
        assertEquals(List.of(2108, 2104), fallback2110.stream().map(PlatformBridgeLoader.AdapterDescriptor::key).toList());

        List<PlatformBridgeLoader.AdapterDescriptor> unsupported2004 = PlatformBridgeLoader.resolveCandidates(
                PlatformVersion.parse("1.20.4-R0.1-SNAPSHOT", false), defaults
        );
        assertTrue(unsupported2004.isEmpty());
    }

    @Test
    void bindsFakeBridgeViaLoader() {
        PlatformVersion v = PlatformVersion.parse("1.21.11-R0.1-SNAPSHOT", false);
        PlatformBridge bridge = PlatformBridgeLoader.bind(
                v,
                getClass().getClassLoader(),
                Logger.getLogger("LoaderTest"),
                List.of(new PlatformBridgeLoader.AdapterDescriptor(1, 21, 2111, FakePlatformBridge.class.getName()))
        );
        assertEquals(2111, bridge.protocolKey());
    }
}
