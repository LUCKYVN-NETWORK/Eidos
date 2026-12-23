package me.stella.eidos.nms.v26_3.packet;

import me.stella.eidos.nms.v26_3.PaperBridge263;
import me.stella.eidos.nms.v26_3.testsupport.ServerLibs;
import me.stella.eidos.platform.bridge.SoundAssetSource;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Verifies {@link PaperBridge263} isolates its {@link SoundAssetSource} strictly to {@code v26_3/sfx/*}.
 */
class SoundAssetIsolation263Test {

    @Test
    void classpathIsolationExcludesOtherVersions() {
        ClassLoader cl = PaperBridge263.class.getClassLoader();
        assertNull(cl.getResource("me/stella/eidos/nms/v1_21_4/sfx/vanilla.esdx"));
        assertNull(cl.getResource("me/stella/eidos/nms/v1_21_4/sfx/vanilla.eswb"));
        assertNull(cl.getResource("me/stella/eidos/nms/v1_21_11/sfx/vanilla.esdx"));
        assertNull(cl.getResource("me/stella/eidos/nms/v1_21_11/sfx/vanilla.eswb"));
        assertEquals("me.stella.eidos.nms.v26_3", PaperBridge263.class.getPackageName());
    }

    @Test
    void bridgeSoundAssetSourceTargets263Only() {
        ServerLibs.assumeAvailable();
        ServerLibs.bootRegistries();
        PaperBridge263 bridge = new PaperBridge263();
        SoundAssetSource source = bridge.soundAssets();
        assertEquals("26.3", source.mcVersion());
        assertTrue(source.toString().contains("sfx/vanilla.esdx"));
        assertFalse(source.toString().contains("1.21.4"));
        assertFalse(source.toString().contains("1.21.11"));
    }
}
