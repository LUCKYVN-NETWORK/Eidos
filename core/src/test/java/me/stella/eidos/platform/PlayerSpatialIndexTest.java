package me.stella.eidos.platform;

import me.stella.eidos.execution.engine.ResilientExecutionEngine;
import me.stella.eidos.platform.spatial.PlayerSnapshot;
import me.stella.eidos.platform.spatial.PlayerSpatialIndex;
import me.stella.eidos.testsupport.FakePlatformBridge;
import me.stella.eidos.testsupport.FakeSyncDispatcher;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.*;

class PlayerSpatialIndexTest {

    private FakeSyncDispatcher sync;
    private ResilientExecutionEngine engine;
    private FakePlatformBridge bridge;
    private PlayerSpatialIndex index;

    @BeforeEach
    void setUp() {
        sync = new FakeSyncDispatcher();
        engine = new ResilientExecutionEngine(Logger.getLogger("SpatialIndexTest"), sync, 2);
        bridge = new FakePlatformBridge();
        index = new PlayerSpatialIndex(bridge, engine, Logger.getLogger("SpatialIndexTest"));
    }

    @AfterEach
    void tearDown() {
        index.shutdown();
        engine.close();
        sync.close();
    }

    @Test
    void chunkBucketQueryMatchesBruteForceAcrossNegativeAndBoundaryCoordinates() {
        UUID worldA = UUID.randomUUID();
        UUID worldB = UUID.randomUUID();
        Map<UUID, PlayerSnapshot> map = new HashMap<>();

        for (int i = 0; i < 500; i++) {
            UUID id = UUID.randomUUID();
            UUID world = (i % 5 == 0) ? worldB : worldA;
            double x = ThreadLocalRandom.current().nextDouble(-256.0, 256.0);
            double y = ThreadLocalRandom.current().nextDouble(0.0, 256.0);
            double z = ThreadLocalRandom.current().nextDouble(-256.0, 256.0);
            map.put(id, new PlayerSnapshot(id, world, x, y, z, bridge.createHandle(id)));
        }
        // Boundary points around chunk -1 / 0
        UUID exactEdge = UUID.randomUUID();
        map.put(exactEdge, new PlayerSnapshot(exactEdge, worldA, -0.01, 64.0, -16.0, bridge.createHandle(exactEdge)));

        index.setSnapshot(map);

        double qx = -8.0, qy = 64.0, qz = -8.0, radius = 48.0;
        double radiusSq = radius * radius;
        Set<UUID> expected = new HashSet<>();
        for (PlayerSnapshot pt : map.values()) {
            if (pt.worldId().equals(worldA)) {
                double dx = pt.x() - qx;
                double dy = pt.y() - qy;
                double dz = pt.z() - qz;
                if (dx * dx + dy * dy + dz * dz <= radiusSq) {
                    expected.add(pt.playerId());
                }
            }
        }

        List<UUID> actual = index.nearby(worldA, qx, qy, qz, radius);
        assertEquals(expected, Set.copyOf(actual));
    }

    @Test
    void removePlayerEvictsFromSnapshot() {
        UUID world = UUID.randomUUID();
        UUID player = UUID.randomUUID();
        index.setSnapshot(Map.of(player, new PlayerSnapshot(player, world, 0, 64, 0, bridge.createHandle(player))));
        assertEquals(1, index.size());

        index.removePlayer(player);
        assertEquals(0, index.size());
        assertNull(index.point(player));
        assertTrue(index.nearby(world, 0, 64, 0, 32).isEmpty());
    }
}
