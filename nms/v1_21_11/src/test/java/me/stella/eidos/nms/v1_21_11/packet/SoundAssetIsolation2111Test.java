package me.stella.eidos.nms.v1_21_11.packet;

import me.stella.eidos.nms.v1_21_11.PaperBridge2111;
import me.stella.eidos.nms.v1_21_11.testsupport.ServerLibs;
import me.stella.eidos.platform.bridge.SoundAssetSource;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Verifies {@link PaperBridge2111} isolates its {@link SoundAssetSource} strictly to {@code v1_21_11/sfx/*}.
 */
class SoundAssetIsolation2111Test {

    @Test
    void classpathIsolationExcludesOtherVersions() {
        ClassLoader cl = PaperBridge2111.class.getClassLoader();
        assertNull(cl.getResource("me/stella/eidos/nms/v1_21_4/sfx/vanilla.esdx"));
        assertNull(cl.getResource("me/stella/eidos/nms/v1_21_4/sfx/vanilla.eswb"));
        assertEquals("me.stella.eidos.nms.v1_21_11", PaperBridge2111.class.getPackageName());
    }

    @Test
    void bridgeSoundAssetSourceTargets12111Only() {
        ServerLibs.assumeAvailable();
        ServerLibs.bootRegistries();
        PaperBridge2111 bridge = new PaperBridge2111();
        SoundAssetSource source = bridge.soundAssets();
        assertEquals("1.21.11", source.mcVersion());
        assertTrue(source.toString().contains("sfx/vanilla.esdx"));
        assertFalse(source.toString().contains("1.21.4"));
    }
}
