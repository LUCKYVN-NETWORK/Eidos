package me.stella.eidos.api;

import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class EidosConfigRenderRangeTest {

    private static EidosConfig fromYaml(String text) {
        YamlConfiguration yaml = new YamlConfiguration();
        try {
            yaml.loadFromString(text);
        } catch (Exception e) {
            throw new AssertionError(e);
        }
        return EidosConfig.fromYaml(yaml);
    }

    @Test
    void autoIsTheDefaultAndFollowsTheViewDistance() {
        assertTrue(Double.isNaN(EidosConfig.defaults().renderRange()));
        assertTrue(Double.isNaN(fromYaml("virtual-entities:\n  render-range: auto\n").renderRange()));
        assertTrue(Double.isNaN(fromYaml("virtual-entities:\n  client-view-limit: 20\n").renderRange()));
        assertEquals(160.0, EidosConfig.defaults().resolveRenderRange(() -> 10));
        assertEquals(96.0, EidosConfig.defaults().resolveRenderRange(() -> 6));
    }

    @Test
    void autoFallsBackToTenChunksWhenTheViewDistanceIsUnavailable() {
        assertEquals(160.0, EidosConfig.defaults().resolveRenderRange(() -> {
            throw new NullPointerException("no server");
        }));
        assertEquals(160.0, EidosConfig.defaults().resolveRenderRange(() -> 0));
    }

    @Test
    void numbersAreBlocksAndZeroOrNegativeIsUnlimited() {
        assertEquals(250.0, fromYaml("virtual-entities:\n  render-range: 250\n").resolveRenderRange(() -> 10));
        assertEquals(64.5, fromYaml("virtual-entities:\n  render-range: '64.5'\n").resolveRenderRange(() -> 10));
        assertEquals(0.0, fromYaml("virtual-entities:\n  render-range: 0\n").resolveRenderRange(() -> 10));
        assertEquals(0.0, fromYaml("virtual-entities:\n  render-range: -1\n").resolveRenderRange(() -> 10));
        assertTrue(Double.isNaN(fromYaml("virtual-entities:\n  render-range: nonsense\n").renderRange()));
    }

    @Test
    void builderSetsTheRange() {
        assertEquals(300.0, EidosConfig.builder().renderRange(300).build().resolveRenderRange(() -> 10));
        assertEquals(0.0, EidosConfig.builder().renderRange(-5).build().resolveRenderRange(() -> 10));
        assertEquals(160.0, EidosConfig.builder().renderRange(300).renderRangeAuto().build()
                .resolveRenderRange(() -> 10));
    }
}
