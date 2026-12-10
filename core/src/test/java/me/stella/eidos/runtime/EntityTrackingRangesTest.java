package me.stella.eidos.runtime;

import me.stella.eidos.runtime.entity.VirtualEntityType;
import me.stella.eidos.runtime.tracking.EntityTrackingRanges;
import me.stella.eidos.runtime.tracking.EntityTrackingRanges.Category;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;

class EntityTrackingRangesTest {

    private static final String SPIGOT = """
            world-settings:
              default:
                entity-tracking-range:
                  players: 100
                  animals: 90
                  monsters: 80
                  misc: 70
                  display: 150
                  other: 60
              arena:
                entity-tracking-range:
                  display: 32
                  other: 16
            """;

    private static YamlConfiguration yaml(String text) {
        YamlConfiguration yaml = new YamlConfiguration();
        try {
            yaml.loadFromString(text);
        } catch (Exception e) {
            throw new AssertionError(e);
        }
        return yaml;
    }

    @Test
    void vanillaDefaultsApplyWithoutAConfiguration() {
        EntityTrackingRanges ranges = EntityTrackingRanges.vanilla();
        UUID world = UUID.randomUUID();
        assertEquals(128, ranges.rangeFor(world, Category.PLAYERS));
        assertEquals(96, ranges.rangeFor(world, Category.ANIMALS));
        assertEquals(96, ranges.rangeFor(world, Category.MONSTERS));
        assertEquals(96, ranges.rangeFor(world, Category.MISC));
        assertEquals(128, ranges.rangeFor(world, Category.DISPLAY));
        assertEquals(64, ranges.rangeFor(world, Category.OTHER));
    }

    @Test
    void virtualEntityTypesMapToTheCategoryOfTheEntityTheyStandInFor() {
        assertEquals(Category.OTHER, EntityTrackingRanges.categoryOf(VirtualEntityType.ARMOR_STAND));
        assertEquals(Category.MISC, EntityTrackingRanges.categoryOf(VirtualEntityType.ITEM));
        assertEquals(Category.DISPLAY, EntityTrackingRanges.categoryOf(VirtualEntityType.BLOCK_DISPLAY));
        assertEquals(Category.DISPLAY, EntityTrackingRanges.categoryOf(VirtualEntityType.ITEM_DISPLAY));
        assertEquals(Category.DISPLAY, EntityTrackingRanges.categoryOf(VirtualEntityType.TEXT_DISPLAY));
        UUID world = UUID.randomUUID();
        EntityTrackingRanges ranges = EntityTrackingRanges.vanilla();
        assertEquals(64, ranges.rangeFor(world, VirtualEntityType.ARMOR_STAND));
        assertEquals(96, ranges.rangeFor(world, VirtualEntityType.ITEM));
        assertEquals(128, ranges.rangeFor(world, VirtualEntityType.TEXT_DISPLAY));
    }

    @Test
    void worldSettingsDefaultOverridesTheVanillaDefaults() {
        EntityTrackingRanges ranges = EntityTrackingRanges.vanilla();
        ranges.load(yaml(SPIGOT));
        UUID unknown = UUID.randomUUID();
        assertEquals(100, ranges.rangeFor(unknown, Category.PLAYERS));
        assertEquals(60, ranges.rangeFor(unknown, VirtualEntityType.ARMOR_STAND));
        assertEquals(70, ranges.rangeFor(unknown, VirtualEntityType.ITEM));
        assertEquals(150, ranges.rangeFor(unknown, VirtualEntityType.TEXT_DISPLAY));
    }

    @Test
    void aWorldSectionOverridesOnlyTheKeysItSets() {
        EntityTrackingRanges ranges = EntityTrackingRanges.vanilla();
        YamlConfiguration spigot = yaml(SPIGOT);
        ranges.load(spigot);
        UUID arena = UUID.randomUUID();
        UUID lobby = UUID.randomUUID();
        ranges.loadWorld(arena, "arena", spigot);
        ranges.loadWorld(lobby, "lobby", spigot);

        assertEquals(32, ranges.rangeFor(arena, VirtualEntityType.BLOCK_DISPLAY));
        assertEquals(16, ranges.rangeFor(arena, VirtualEntityType.ARMOR_STAND));
        assertEquals(70, ranges.rangeFor(arena, VirtualEntityType.ITEM), "unset key falls back to default");
        assertEquals(150, ranges.rangeFor(lobby, VirtualEntityType.BLOCK_DISPLAY), "world without a section");
        assertEquals(2, ranges.worldCount());

        ranges.forgetWorld(arena);
        assertEquals(1, ranges.worldCount());
        assertEquals(150, ranges.rangeFor(arena, VirtualEntityType.BLOCK_DISPLAY));
    }

    @Test
    void missingKeysAndNullConfigurationFallBackToVanilla() {
        EntityTrackingRanges ranges = EntityTrackingRanges.vanilla();
        ranges.load(yaml("world-settings:\n  default:\n    entity-tracking-range:\n      misc: 40\n"));
        UUID world = UUID.randomUUID();
        assertEquals(40, ranges.rangeFor(world, Category.MISC));
        assertEquals(128, ranges.rangeFor(world, Category.DISPLAY));

        ranges.load(null);
        assertEquals(96, ranges.rangeFor(world, Category.MISC));
    }
}
