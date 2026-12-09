package me.stella.eidos.api;

import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class EidosConfigReloadGuardTest {

    @Test
    void enabledByDefault() {
        assertTrue(EidosConfig.defaults().reloadGuardEnabled());
        assertTrue(EidosConfig.builder().build().reloadGuardEnabled());
        assertTrue(EidosConfig.fromYaml(new YamlConfiguration()).reloadGuardEnabled());
    }

    @Test
    void yamlAndBuilderOverride() {
        YamlConfiguration yaml = new YamlConfiguration();
        yaml.set("reload-guard.enabled", false);
        assertFalse(EidosConfig.fromYaml(yaml).reloadGuardEnabled());
        assertFalse(EidosConfig.builder().reloadGuardEnabled(false).build().reloadGuardEnabled());
    }
}
