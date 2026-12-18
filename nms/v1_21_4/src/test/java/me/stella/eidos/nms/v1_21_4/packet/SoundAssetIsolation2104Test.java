package me.stella.eidos.nms.v1_21_4.packet;

import me.stella.eidos.nms.v1_21_4.PaperBridge2104;
import me.stella.eidos.nms.v1_21_4.testsupport.ServerLibs;
import me.stella.eidos.platform.bridge.SoundAssetSource;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Verifies {@link PaperBridge2104} isolates its {@link SoundAssetSource} strictly to {@code v1_21_4/sfx/*}.
 */
class SoundAssetIsolation2104Test {

    @Test
    void classpathIsolationExcludesOtherVersions() {
        ClassLoader cl = PaperBridge2104.class.getClassLoader();
        assertNull(cl.getResource("me/stella/eidos/nms/v1_21_11/sfx/vanilla.esdx"));
        assertNull(cl.getResource("me/stella/eidos/nms/v1_21_11/sfx/vanilla.eswb"));
        // Even when cook is skipped, the anchor package resolves only within v1_21_4
        assertEquals("me.stella.eidos.nms.v1_21_4", PaperBridge2104.class.getPackageName());
    }

    @Test
    void bridgeSoundAssetSourceTargets1214Only() {
        ServerLibs.assumeAvailable();
        ServerLibs.bootRegistries();
        PaperBridge2104 bridge = new PaperBridge2104();
        SoundAssetSource source = bridge.soundAssets();
        assertEquals("1.21.4", source.mcVersion());
        assertTrue(source.toString().contains("sfx/vanilla.esdx"));
        assertFalse(source.toString().contains("1.21.11"));
    }
}
