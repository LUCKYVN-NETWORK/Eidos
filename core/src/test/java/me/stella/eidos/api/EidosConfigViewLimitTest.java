package me.stella.eidos.api;

import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class EidosConfigViewLimitTest {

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
    void noCapIsTheDefault() {
        assertEquals(0, EidosConfig.defaults().clientViewLimit());
        assertEquals(0, EidosConfig.builder().build().clientViewLimit());
        assertEquals(0, fromYaml("execution:\n  async-threads: 4\n").clientViewLimit());
        assertEquals(0, EidosConfig.fromYaml(new YamlConfiguration()).clientViewLimit());
    }

    @Test
    void zeroOrNegativeMeansUnlimitedAndAPositiveValueIsACap() {
        assertEquals(0, fromYaml("virtual-entities:\n  client-view-limit: 0\n").clientViewLimit());
        assertEquals(0, fromYaml("virtual-entities:\n  client-view-limit: -5\n").clientViewLimit());
        assertEquals(50, fromYaml("virtual-entities:\n  client-view-limit: 50\n").clientViewLimit());
        assertEquals(0, EidosConfig.builder().clientViewLimit(-1).build().clientViewLimit());
        assertEquals(20, EidosConfig.builder().clientViewLimit(20).build().clientViewLimit());
    }
}
