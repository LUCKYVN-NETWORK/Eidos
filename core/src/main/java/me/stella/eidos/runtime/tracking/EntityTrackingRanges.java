package me.stella.eidos.runtime.tracking;

import me.stella.eidos.runtime.entity.VirtualEntityType;
import org.bukkit.configuration.ConfigurationSection;
import org.jetbrains.annotations.Nullable;

import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Per-category entity tracking ranges, in blocks, as configured under {@code world-settings.<world>.
 * entity-tracking-range} in {@code spigot.yml}: the world's own section, then {@code world-settings.default},
 * then the vanilla defaults. Virtual entities map to the category vanilla uses for the real entity they
 * stand in for: armor stands are {@code other}, dropped items {@code misc}, displays {@code display}.
 * <p>
 * Loaded on the main thread; read from any thread.
 */
public final class EntityTrackingRanges {

    /** Spigot's entity-tracking-range categories with their default range in blocks. */
    public enum Category {
        PLAYERS("players", 128),
        ANIMALS("animals", 96),
        MONSTERS("monsters", 96),
        MISC("misc", 96),
        DISPLAY("display", 128),
        OTHER("other", 64);

        private final String key;
        private final int vanillaRange;

        Category(String key, int vanillaRange) {
            this.key = key;
            this.vanillaRange = vanillaRange;
        }

        public String key() {
            return key;
        }

        public int vanillaRange() {
            return vanillaRange;
        }
    }

    private static final int[] VANILLA = vanillaRanges();

    private volatile int[] defaults = VANILLA;
    private final ConcurrentHashMap<UUID, int[]> byWorld = new ConcurrentHashMap<>();

    /** The category the real entity a virtual entity of {@code type} stands in for is tracked under. */
    public static Category categoryOf(VirtualEntityType type) {
        return switch (type) {
            case ARMOR_STAND -> Category.OTHER;
            case ITEM -> Category.MISC;
            case BLOCK_DISPLAY, ITEM_DISPLAY, TEXT_DISPLAY -> Category.DISPLAY;
        };
    }

    /** Vanilla defaults for every world until {@link #load} is called. */
    public static EntityTrackingRanges vanilla() {
        return new EntityTrackingRanges();
    }

    /**
     * Replaces the ranges used for worlds without their own entry with those of {@code world-settings.default}
     * in {@code spigotConfig} ({@code null}: the vanilla defaults), and forgets every world entry.
     */
    public void load(@Nullable ConfigurationSection spigotConfig) {
        byWorld.clear();
        defaults = read(spigotConfig, null, VANILLA);
    }

    /** Reads the ranges of one world, falling back to the defaults last passed to {@link #load}. */
    public void loadWorld(UUID worldId, String worldName, @Nullable ConfigurationSection spigotConfig) {
        if (worldId != null && worldName != null) {
            byWorld.put(worldId, read(spigotConfig, worldName, defaults));
        }
    }

    public void forgetWorld(UUID worldId) {
        if (worldId != null) {
            byWorld.remove(worldId);
        }
    }

    /** Number of worlds with their own entry. */
    public int worldCount() {
        return byWorld.size();
    }

    /** Range in blocks for {@code category} in {@code worldId}; the defaults for a world not loaded. */
    public int rangeFor(@Nullable UUID worldId, Category category) {
        int[] ranges = worldId == null ? null : byWorld.get(worldId);
        return (ranges != null ? ranges : defaults)[category.ordinal()];
    }

    public int rangeFor(@Nullable UUID worldId, VirtualEntityType type) {
        return rangeFor(worldId, categoryOf(type));
    }

    private static int[] read(@Nullable ConfigurationSection root, @Nullable String world, int[] fallback) {
        int[] out = fallback.clone();
        if (root == null) {
            return out;
        }
        ConfigurationSection settings = root.getConfigurationSection("world-settings");
        if (settings == null) {
            return out;
        }
        ConfigurationSection scope = settings.getConfigurationSection(world == null ? "default" : world);
        ConfigurationSection ranges = scope == null ? null : scope.getConfigurationSection("entity-tracking-range");
        if (ranges == null) {
            return out;
        }
        for (Category category : Category.values()) {
            Object raw = ranges.get(category.key());
            if (raw instanceof Number number) {
                out[category.ordinal()] = number.intValue();
            }
        }
        return out;
    }

    private static int[] vanillaRanges() {
        int[] out = new int[Category.values().length];
        for (Category category : Category.values()) {
            out[category.ordinal()] = category.vanillaRange();
        }
        return out;
    }
}
