package me.stella.eidos.platform.bridge;

import me.stella.eidos.effects.hud.BossBarPatch;
import me.stella.eidos.platform.bridge.PlatformBridgeLoader.AdapterDescriptor;
import me.stella.eidos.testsupport.FakePlatformBridge;
import net.kyori.adventure.bossbar.BossBar;
import net.kyori.adventure.text.Component;
import org.bukkit.Material;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.logging.Logger;

import static me.stella.eidos.platform.bridge.PlatformBridgeLoader.bind;
import static me.stella.eidos.platform.bridge.PlatformBridgeLoader.defaultAdapters;
import static me.stella.eidos.platform.bridge.PlatformBridgeLoader.resolveCandidates;
import static org.junit.jupiter.api.Assertions.*;

class PlatformVersionAndLoaderTest {

    @Test
    void parsesStandardAndCompactBukkitVersions() {
        PlatformVersion v2104 = PlatformVersion.parse("1.21.4-R0.1-SNAPSHOT");
        assertEquals(1, v2104.major());
        assertEquals(21, v2104.minor());
        assertEquals(4, v2104.patch());
        assertEquals(2104, v2104.key());

        PlatformVersion v2111 = PlatformVersion.parse("1.21.11-R0.1-SNAPSHOT");
        assertEquals(2111, v2111.key());

        PlatformVersion v2100 = PlatformVersion.parse("1.21");
        assertEquals(2100, v2100.key());
    }

    @Test
    void rejectsMalformedVersions() {
        assertThrows(IllegalArgumentException.class, () -> PlatformVersion.parse("invalid"));
        assertThrows(IllegalArgumentException.class, () -> PlatformVersion.parse("1.xx.4-R0.1"));
    }

    @Test
    void resolvesOnlyBridgesWhoseVersionRangeCoversTheServer() {
        List<PlatformBridgeLoader.AdapterDescriptor> defaults = PlatformBridgeLoader.defaultAdapters();

        List<PlatformBridgeLoader.AdapterDescriptor> paper2111 = PlatformBridgeLoader.resolveCandidates(
                PlatformVersion.parse("1.21.11-R0.1-SNAPSHOT"), defaults
        );
        assertEquals(List.of("me.stella.eidos.nms.v1_21_11.PaperBridge2111"),
                paper2111.stream().map(PlatformBridgeLoader.AdapterDescriptor::className).toList());

        List<PlatformBridgeLoader.AdapterDescriptor> fallback2110 = PlatformBridgeLoader.resolveCandidates(
                PlatformVersion.parse("1.21.10-R0.1-SNAPSHOT"), defaults
        );
        assertTrue(fallback2110.isEmpty(), "1.21.4 bridge must not bind on 1.21.10");
        for (String unsupported : List.of("1.21.5-R0.1-SNAPSHOT", "1.21.8-R0.1-SNAPSHOT", "1.21.3-R0.1-SNAPSHOT")) {
            assertTrue(PlatformBridgeLoader.resolveCandidates(PlatformVersion.parse(unsupported), defaults).isEmpty(),
                    unsupported);
        }
        assertEquals(List.of(2104), PlatformBridgeLoader.resolveCandidates(
                PlatformVersion.parse("1.21.4-R0.1-SNAPSHOT"), defaults
        ).stream().map(PlatformBridgeLoader.AdapterDescriptor::key).toList());
        assertEquals(List.of(2111), PlatformBridgeLoader.resolveCandidates(
                PlatformVersion.parse("1.21.12-R0.1-SNAPSHOT"), defaults
        ).stream().map(PlatformBridgeLoader.AdapterDescriptor::key).toList());
        assertThrows(IllegalArgumentException.class,
                () -> new PlatformBridgeLoader.AdapterDescriptor(1, 21, 2111, 2104, "bad.Range"));

        List<PlatformBridgeLoader.AdapterDescriptor> unsupported2004 = PlatformBridgeLoader.resolveCandidates(
                PlatformVersion.parse("1.20.4-R0.1-SNAPSHOT"), defaults
        );
        assertTrue(unsupported2004.isEmpty());
    }

    @Test
    void bindsFakeBridgeAndExercisesHudWorldAndCapabilities() {
        PlatformVersion v = PlatformVersion.parse("1.21.11-R0.1-SNAPSHOT");
        PlatformBridge bridge = PlatformBridgeLoader.bind(
                v,
                getClass().getClassLoader(),
                Logger.getLogger("LoaderTest"),
                List.of(new PlatformBridgeLoader.AdapterDescriptor(1, 21, 2111, FakePlatformBridge.class.getName()))
        );
        assertEquals(2111, bridge.protocolKey());
        assertTrue(bridge.capabilities().hudPackets());
        assertTrue(bridge.capabilities().worldPackets());
        assertTrue(bridge.capabilities().itemNbtCodec());

        BossBarPatch patch = BossBarPatch.add(
                UUID.randomUUID(), Component.text("Boss"), 1.5f,
                BossBar.Color.RED, BossBar.Overlay.PROGRESS, Set.of()
        );
        assertEquals(1.0f, patch.progress());
        assertNotNull(bridge.createBossBarPacket(patch));
        assertNotNull(bridge.createActionBarPacket(Component.text("Hi")));
        assertNotNull(bridge.createScreenTintPacket(0, 0, 5));
        assertNotNull(bridge.createFakeBlockPacket(1, 64, 1, Material.STONE, null));
        assertNotNull(bridge.createHeadRotationPacket(42, 90.0f));
        assertNotNull(bridge.createChunkRenderDistancePacket(10));
        assertNotNull(bridge.createSimulationDistancePacket(8));
    }

    @Test
    void calendarVersionsParseAndBindTheBridgeOfTheirRelease() {
        record Case(String bukkitVersion, int patch, int key, String printed) {
        }
        for (Case expected : List.of(
                new Case("26.3-R0.1-SNAPSHOT", 0, 300, "26.3"),
                new Case("26.3.build.277-stable", 0, 300, "26.3"),
                new Case("26.3.build.41-alpha", 0, 300, "26.3"), // Leaf's format
                new Case("26.3.1.build.5-alpha", 1, 301, "26.3.1"))) {
            PlatformVersion version = PlatformVersion.parse(expected.bukkitVersion());
            assertEquals(expected.patch(), version.patch(), expected.bukkitVersion());
            assertEquals(expected.key(), version.key(), expected.bukkitVersion());
            assertEquals(expected.printed(), version.versionString(), expected.bukkitVersion());
            assertEquals(List.of("me.stella.eidos.nms.v26_3.PaperBridge263"),
                    resolveCandidates(version, defaultAdapters()).stream()
                            .map(AdapterDescriptor::className).toList(),
                    expected.bukkitVersion());
        }
        assertEquals("1.21.0", PlatformVersion.parse("1.21").versionString());
        assertEquals("1.21.4", PlatformVersion.parse("1.21.4-R0.1-SNAPSHOT").versionString());
    }

    @Test
    void otherCalendarReleasesAreRejectedWithReadableRanges() {
        for (String unsupported : List.of("26.2.build.10-stable", "26.4.build.1-alpha")) {
            PlatformVersion version = PlatformVersion.parse(unsupported);
            assertTrue(resolveCandidates(version, defaultAdapters()).isEmpty(), unsupported);
            IllegalStateException failure = assertThrows(IllegalStateException.class,
                    () -> bind(version, getClass().getClassLoader(), Logger.getLogger("LoaderTest"),
                            defaultAdapters()));
            assertTrue(failure.getMessage().contains(
                    "Supported versions: 26.3.x, 1.21.11 and later 1.21.x, 1.21.4."), failure.getMessage());
        }
    }

    @Test
    void buildWithoutTheBridgeNamesTheJarToInstall() {
        assertMissingBridgeAdvice("1.21.4-R0.1-SNAPSHOT", 1, 21, 2104, "1.21.4. Install Eidos.jar instead");
        assertMissingBridgeAdvice("26.3.build.277-stable", 26, 3, 300, "26.3. Install Eidos-26.jar instead");
    }

    @Test
    void incompatibleBridgeKeepsTheBindingFailureMessage() {
        List<AdapterDescriptor> adapters = List.of(
                new AdapterDescriptor(1, 21, 2104, "missing.Bridge"),
                new AdapterDescriptor(1, 21, 2100, IncompatibleBridge.class.getName()));
        IllegalStateException failure = assertThrows(IllegalStateException.class,
                () -> bind(PlatformVersion.parse("1.21.4-R0.1-SNAPSHOT"), getClass().getClassLoader(),
                        Logger.getLogger("LoaderTest"), adapters));
        assertEquals("Failed to bind any compatible Eidos NMS bridge for Minecraft 1.21.4", failure.getMessage());
    }

    private void assertMissingBridgeAdvice(String bukkitVersion, int major, int minor, int key, String advice) {
        IllegalStateException failure = assertThrows(IllegalStateException.class,
                () -> bind(PlatformVersion.parse(bukkitVersion), getClass().getClassLoader(),
                        Logger.getLogger("LoaderTest"),
                        List.of(new AdapterDescriptor(major, minor, key, "missing.Bridge"))));
        assertTrue(failure.getMessage().startsWith(
                "This Eidos build does not include the NMS bridge for Minecraft " + advice), failure.getMessage());
        assertInstanceOf(ClassNotFoundException.class, failure.getCause());
    }

    /** A bridge class that is present but cannot be created, standing in for a failed compatibility check. */
    public static final class IncompatibleBridge {
    }
}
