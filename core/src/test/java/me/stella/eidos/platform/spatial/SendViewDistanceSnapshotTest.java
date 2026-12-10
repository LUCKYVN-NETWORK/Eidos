package me.stella.eidos.platform.spatial;

import me.stella.eidos.execution.engine.ResilientExecutionEngine;
import me.stella.eidos.testsupport.FakePlatformBridge;
import me.stella.eidos.testsupport.FakeSyncDispatcher;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.entity.Player;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Proxy;
import java.util.UUID;
import java.util.logging.Level;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** The snapshot carries the player's send view distance, captured with the position on the main thread. */
class SendViewDistanceSnapshotTest {

    private static World world(UUID id) {
        return (World) Proxy.newProxyInstance(World.class.getClassLoader(), new Class<?>[]{World.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "getUID" -> id;
                    case "equals" -> proxy == args[0];
                    case "hashCode" -> id.hashCode();
                    default -> null;
                });
    }

    private static Player player(UUID id, World in, int sendDistance) {
        return (Player) Proxy.newProxyInstance(Player.class.getClassLoader(), new Class<?>[]{Player.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "getUniqueId" -> id;
                    case "isOnline" -> true;
                    case "getLocation" -> new Location(in, 1, 64, 2);
                    case "getSendViewDistance" -> sendDistance;
                    case "equals" -> proxy == args[0];
                    case "hashCode" -> id.hashCode();
                    default -> null;
                });
    }

    @Test
    void seedingRecordsTheSendViewDistance() {
        Logger log = Logger.getLogger("SendViewDistanceSnapshotTest");
        log.setLevel(Level.OFF);
        FakeSyncDispatcher sync = new FakeSyncDispatcher();
        ResilientExecutionEngine engine = new ResilientExecutionEngine(log, sync, 2);
        try {
            PlayerSpatialIndex index = new PlayerSpatialIndex(new FakePlatformBridge(), engine, log);
            UUID id = UUID.randomUUID();
            World w = world(UUID.randomUUID());

            index.seedPlayer(player(id, w, 7));
            assertEquals(7, index.point(id).sendViewDistance());

            index.seedPlayer(player(id, w, 12), new Location(w, 500, 64, 500));
            assertEquals(12, index.point(id).sendViewDistance());
            assertEquals(500.0, index.point(id).x());
            index.shutdown();
        } finally {
            engine.close();
            sync.close();
        }
    }

    @Test
    void snapshotsDefaultToAnUnknownDistanceAndKeepItWhenCopied() {
        UUID id = UUID.randomUUID();
        UUID w = UUID.randomUUID();
        PlayerSnapshot plain = new PlayerSnapshot(id, w, 0, 64, 0);
        assertEquals(0, plain.sendViewDistance());
        assertEquals(9, plain.withSendViewDistance(9).sendViewDistance());
        assertEquals(0, new PlayerSnapshot(id, w, 0, 64, 0, null, -3).sendViewDistance());
    }
}
