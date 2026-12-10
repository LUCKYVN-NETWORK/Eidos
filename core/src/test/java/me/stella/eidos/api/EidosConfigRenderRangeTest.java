package me.stella.eidos.api;

import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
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
    void vanillaIsTheDefault() {
        assertTrue(EidosConfig.defaults().vanillaRenderRange());
        assertTrue(fromYaml("virtual-entities:\n  render-range: vanilla\n").vanillaRenderRange());
        assertTrue(fromYaml("virtual-entities:\n  client-view-limit: 20\n").vanillaRenderRange());
        assertTrue(EidosConfig.builder().build().vanillaRenderRange());
    }

    @Test
    void oldAutoValueMapsToVanilla() {
        assertTrue(fromYaml("virtual-entities:\n  render-range: auto\n").vanillaRenderRange());
        assertTrue(EidosConfig.builder().renderRange(300).renderRangeAuto().build().vanillaRenderRange());
    }

    @Test
    void numbersAreBlocksAndZeroOrNegativeIsUnlimited() {
        assertEquals(250.0, fromYaml("virtual-entities:\n  render-range: 250\n").renderRange());
        assertEquals(64.5, fromYaml("virtual-entities:\n  render-range: '64.5'\n").renderRange());
        assertEquals(0.0, fromYaml("virtual-entities:\n  render-range: 0\n").renderRange());
        assertEquals(0.0, fromYaml("virtual-entities:\n  render-range: -1\n").renderRange());
        assertFalse(fromYaml("virtual-entities:\n  render-range: 250\n").vanillaRenderRange());
        assertTrue(fromYaml("virtual-entities:\n  render-range: nonsense\n").vanillaRenderRange());
    }

    @Test
    void builderSetsTheRange() {
        assertEquals(300.0, EidosConfig.builder().renderRange(300).build().renderRange());
        assertEquals(0.0, EidosConfig.builder().renderRange(-5).build().renderRange());
        assertTrue(EidosConfig.builder().renderRange(300).renderRangeVanilla().build().vanillaRenderRange());
    }
}
