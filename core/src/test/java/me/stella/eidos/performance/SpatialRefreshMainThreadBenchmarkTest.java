package me.stella.eidos.performance;

import me.stella.eidos.platform.spatial.PlayerSnapshot;
import me.stella.eidos.platform.spatial.PlayerSpatialIndex.WorldSpatialSnapshot;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Main-thread share of a spatial refresh. The main thread only copies player positions into a list; hashing,
 * chunk bucketing and freezing happen on a virtual thread. This compares that against doing the whole build
 * on the main thread.
 */
class SpatialRefreshMainThreadBenchmarkTest {

    private static final int ROUNDS = 2_000;

    @Test
    void mainThreadOnlyCopiesPositions() {
        for (int players : new int[]{500, 1_000}) {
            Source[] source = source(players);
            long sink = 0;
            for (int warm = 0; warm < 3; warm++) {
                sink += timeListCapture(source, ROUNDS / 4) + timeFullBuild(source, ROUNDS / 4);
            }
            long listNanos = timeListCapture(source, ROUNDS);
            long buildNanos = timeFullBuild(source, ROUNDS);
            assertEquals(players, WorldSpatialSnapshot.fromSnapshots(capture(source)).size());

            double listUs = listNanos / 1_000.0 / ROUNDS;
            double buildUs = buildNanos / 1_000.0 / ROUNDS;
            System.out.printf("[SpatialRefresh] %d players: main thread %.1f us (list capture) vs %.1f us "
                    + "(capture + build on main), %.1fx%n", players, listUs, buildUs, buildUs / listUs);
            assertTrue(listNanos * 2 < buildNanos,
                    "list capture should cost well under half the full build: " + listUs + " vs " + buildUs + sink);
        }
    }

    @Test
    void joinUpdatesOnlyTheAffectedChunk() {
        for (int players : new int[]{500, 1_000}) {
            Source[] source = source(players);
            Map<UUID, PlayerSnapshot> map = new HashMap<>();
            for (Source s : source) {
                map.put(s.id, new PlayerSnapshot(s.id, s.world, s.x, s.y, s.z, s.handle));
            }
            WorldSpatialSnapshot base = WorldSpatialSnapshot.fromMap(map);
            int rounds = 2_000;
            long sink = 0;
            long fullNanos = 0;
            long incrementalNanos = 0;
            for (int pass = 0; pass < 4; pass++) {
                long start = System.nanoTime();
                for (int r = 0; r < rounds; r++) {
                    UUID id = UUID.randomUUID();
                    Map<UUID, PlayerSnapshot> next = new HashMap<>(base.byPlayer());
                    next.put(id, new PlayerSnapshot(id, source[0].world, r % 500, 64, r % 300, null));
                    sink += WorldSpatialSnapshot.fromMap(next).size();
                }
                fullNanos = System.nanoTime() - start;
                start = System.nanoTime();
                for (int r = 0; r < rounds; r++) {
                    UUID id = UUID.randomUUID();
                    sink += base.withPoint(new PlayerSnapshot(id, source[0].world, r % 500, 64, r % 300, null)).size();
                }
                incrementalNanos = System.nanoTime() - start;
            }
            double fullUs = fullNanos / 1_000.0 / rounds;
            double incUs = incrementalNanos / 1_000.0 / rounds;
            System.out.printf("[SpatialJoin] %d players: per join %.1f us (full rebuild) -> %.1f us (incremental), "
                    + "50-join burst %.2f ms -> %.2f ms%n", players, fullUs, incUs, fullUs * 50 / 1_000, incUs * 50 / 1_000);
            assertTrue(incrementalNanos * 4 < fullNanos, "incremental join regressed: " + incUs + " vs " + fullUs + " us" + (sink == 42 ? "" : ""));
        }
    }

    private static long timeListCapture(Source[] source, int rounds) {
        long start = System.nanoTime();
        long sink = 0;
        for (int r = 0; r < rounds; r++) {
            sink += capture(source).size();
        }
        return System.nanoTime() - start + (sink == 42 ? 1 : 0);
    }

    private static long timeFullBuild(Source[] source, int rounds) {
        long start = System.nanoTime();
        long sink = 0;
        for (int r = 0; r < rounds; r++) {
            Map<UUID, PlayerSnapshot> next = new HashMap<>(source.length * 2);
            for (Source s : source) {
                next.put(s.id, new PlayerSnapshot(s.id, s.world, s.x, s.y, s.z, s.handle));
            }
            sink += WorldSpatialSnapshot.fromMap(next).size();
        }
        return System.nanoTime() - start + (sink == 42 ? 1 : 0);
    }

    private static List<PlayerSnapshot> capture(Source[] source) {
        List<PlayerSnapshot> out = new ArrayList<>(source.length);
        for (Source s : source) {
            out.add(new PlayerSnapshot(s.id, s.world, s.x, s.y, s.z, s.handle));
        }
        return out;
    }

    private static Source[] source(int players) {
        UUID[] worlds = {UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID()};
        Source[] out = new Source[players];
        for (int i = 0; i < players; i++) {
            out[i] = new Source(UUID.randomUUID(), worlds[i % worlds.length],
                    (i * 37 % 2_000) - 1_000.0, 64.0, (i * 53 % 2_000) - 1_000.0, new Object());
        }
        return out;
    }

    private record Source(UUID id, UUID world, double x, double y, double z, Object handle) {
    }
}
