package me.stella.eidos.platform.spatial;

import me.stella.eidos.platform.spatial.PlayerSpatialIndex.WorldSpatialSnapshot;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;

class IncrementalSnapshotParityTest {

    private final UUID[] worlds = {UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID()};

    @Test
    void incrementalUpdatesMatchAFullRebuildAfterEveryStep() {
        for (long seed = 1; seed <= 20; seed++) {
            Random random = new Random(seed);
            Map<UUID, PlayerSnapshot> truth = new HashMap<>();
            List<UUID> ids = new ArrayList<>();
            WorldSpatialSnapshot incremental = WorldSpatialSnapshot.EMPTY;

            for (int step = 0; step < 400; step++) {
                int action = random.nextInt(10);
                if (action < 4 || ids.isEmpty()) {
                    UUID id = UUID.randomUUID();
                    PlayerSnapshot point = randomPoint(random, id);
                    ids.add(id);
                    truth.put(id, point);
                    incremental = incremental.withPoint(point);
                } else if (action < 6) {
                    UUID id = ids.get(random.nextInt(ids.size()));
                    PlayerSnapshot old = truth.get(id);
                    PlayerSnapshot moved = new PlayerSnapshot(id, old.worldId(),
                            old.x() + random.nextDouble(-3, 3), old.y(), old.z() + random.nextDouble(-3, 3), null);
                    truth.put(id, moved);
                    incremental = incremental.withPoint(moved);
                } else if (action < 8) {
                    UUID id = ids.get(random.nextInt(ids.size()));
                    PlayerSnapshot elsewhere = randomPoint(random, id);
                    truth.put(id, elsewhere);
                    incremental = incremental.withPoint(elsewhere);
                } else {
                    UUID id = ids.remove(random.nextInt(ids.size()));
                    truth.remove(id);
                    incremental = incremental.withoutPlayer(id);
                }
                assertParity(truth, incremental, random, "seed " + seed + " step " + step);
            }
        }
    }

    @Test
    void earlierSnapshotsNeverChange() {
        Random random = new Random(7);
        WorldSpatialSnapshot base = WorldSpatialSnapshot.EMPTY;
        for (int i = 0; i < 50; i++) {
            base = base.withPoint(randomPoint(random, UUID.randomUUID()));
        }
        Map<UUID, PlayerSnapshot> frozen = new HashMap<>(base.byPlayer());
        List<HashSet<UUID>> before = new ArrayList<>();
        for (UUID world : worlds) {
            before.add(new HashSet<>(base.nearby(world, 0, 64, 0, 200)));
        }

        WorldSpatialSnapshot derived = base;
        for (UUID id : frozen.keySet()) {
            derived = derived.withPoint(new PlayerSnapshot(id, worlds[0], 1, 64, 1, null));
        }
        derived = derived.withoutPlayer(frozen.keySet().iterator().next());

        assertEquals(frozen, base.byPlayer());
        for (int i = 0; i < worlds.length; i++) {
            assertEquals(before.get(i), new HashSet<>(base.nearby(worlds[i], 0, 64, 0, 200)));
        }
        assertEquals(49, derived.size());
    }

    @Test
    void derivedSnapshotsAreReadOnlyAndRemovingAnAbsentPlayerIsFree() {
        WorldSpatialSnapshot one = WorldSpatialSnapshot.EMPTY.withPoint(randomPoint(new Random(1), UUID.randomUUID()));

        assertThrows(UnsupportedOperationException.class, () -> one.byPlayer().clear());
        assertSame(one, one.withoutPlayer(UUID.randomUUID()));
        assertSame(one, one.withoutPlayer(null));
        assertSame(WorldSpatialSnapshot.EMPTY, one.withoutPlayer(one.byPlayer().keySet().iterator().next()));
    }

    private void assertParity(Map<UUID, PlayerSnapshot> truth, WorldSpatialSnapshot incremental, Random random, String at) {
        WorldSpatialSnapshot rebuilt = WorldSpatialSnapshot.fromMap(truth);
        assertEquals(rebuilt.byPlayer(), incremental.byPlayer(), at);
        for (int q = 0; q < 6; q++) {
            UUID world = worlds[random.nextInt(worlds.length)];
            double x = random.nextDouble(-120, 120);
            double z = random.nextDouble(-120, 120);
            double radius = random.nextDouble(0, 64);
            assertEquals(new HashSet<>(rebuilt.nearby(world, x, 64, z, radius)),
                    new HashSet<>(incremental.nearby(world, x, 64, z, radius)), at + " query " + q);
        }
    }

    private PlayerSnapshot randomPoint(Random random, UUID id) {
        return new PlayerSnapshot(id, worlds[random.nextInt(worlds.length)],
                random.nextDouble(-100, 100), 64, random.nextDouble(-100, 100), null);
    }
}
