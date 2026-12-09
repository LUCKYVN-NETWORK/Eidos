package me.stella.eidos.platform.bridge;

import me.stella.eidos.effects.hud.BossBarPatch;
import me.stella.eidos.testsupport.FakePlatformBridge;
import net.kyori.adventure.bossbar.BossBar;
import net.kyori.adventure.text.Component;
import org.bukkit.Material;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Set;
import java.util.UUID;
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
    void resolvesOnlyBridgesWhoseVersionRangeCoversTheServer() {
        List<PlatformBridgeLoader.AdapterDescriptor> defaults = PlatformBridgeLoader.defaultAdapters();

        List<PlatformBridgeLoader.AdapterDescriptor> paper2111 = PlatformBridgeLoader.resolveCandidates(
                PlatformVersion.parse("1.21.11-R0.1-SNAPSHOT", false), defaults
        );
        assertEquals(List.of("me.stella.eidos.nms.v1_21_11.PaperBridge2111"),
                paper2111.stream().map(PlatformBridgeLoader.AdapterDescriptor::className).toList());

        assertTrue(defaults.stream().noneMatch(PlatformBridgeLoader.AdapterDescriptor::folia),
                "Folia adapters are not shipped");

        List<PlatformBridgeLoader.AdapterDescriptor> foliaOnly = List.of(
                new PlatformBridgeLoader.AdapterDescriptor(1, 21, 2111, true, "folia.Bridge"),
                new PlatformBridgeLoader.AdapterDescriptor(1, 21, 2111, false, "paper.Bridge"));
        assertEquals(List.of("folia.Bridge", "paper.Bridge"), PlatformBridgeLoader.resolveCandidates(
                PlatformVersion.parse("1.21.11-R0.1-SNAPSHOT", true), foliaOnly
        ).stream().map(PlatformBridgeLoader.AdapterDescriptor::className).toList());
        assertEquals(List.of("paper.Bridge"), PlatformBridgeLoader.resolveCandidates(
                PlatformVersion.parse("1.21.11-R0.1-SNAPSHOT", false), foliaOnly
        ).stream().map(PlatformBridgeLoader.AdapterDescriptor::className).toList());

        List<PlatformBridgeLoader.AdapterDescriptor> fallback2110 = PlatformBridgeLoader.resolveCandidates(
                PlatformVersion.parse("1.21.10-R0.1-SNAPSHOT", false), defaults
        );
        assertTrue(fallback2110.isEmpty(), "1.21.4 bridge must not bind on 1.21.10");
        for (String unsupported : List.of("1.21.5-R0.1-SNAPSHOT", "1.21.8-R0.1-SNAPSHOT", "1.21.3-R0.1-SNAPSHOT")) {
            assertTrue(PlatformBridgeLoader.resolveCandidates(PlatformVersion.parse(unsupported, false), defaults).isEmpty(),
                    unsupported);
        }
        assertEquals(List.of(2104), PlatformBridgeLoader.resolveCandidates(
                PlatformVersion.parse("1.21.4-R0.1-SNAPSHOT", false), defaults
        ).stream().map(PlatformBridgeLoader.AdapterDescriptor::key).toList());
        assertEquals(List.of(2111), PlatformBridgeLoader.resolveCandidates(
                PlatformVersion.parse("1.21.12-R0.1-SNAPSHOT", false), defaults
        ).stream().map(PlatformBridgeLoader.AdapterDescriptor::key).toList());
        assertThrows(IllegalArgumentException.class,
                () -> new PlatformBridgeLoader.AdapterDescriptor(1, 21, 2111, 2104, false, "bad.Range"));

        List<PlatformBridgeLoader.AdapterDescriptor> unsupported2004 = PlatformBridgeLoader.resolveCandidates(
                PlatformVersion.parse("1.20.4-R0.1-SNAPSHOT", false), defaults
        );
        assertTrue(unsupported2004.isEmpty());
    }

    @Test
    void bindsFakeBridgeAndExercisesHudWorldAndCapabilities() {
        PlatformVersion v = PlatformVersion.parse("1.21.11-R0.1-SNAPSHOT", false);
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
}
