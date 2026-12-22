package me.stella.eidos.platform.spatial;

import me.stella.eidos.api.ScopeId;
import me.stella.eidos.execution.contract.ExecutionMode;
import me.stella.eidos.execution.engine.ResilientExecutionEngine;
import me.stella.eidos.platform.bridge.ClientProtocolGate;
import me.stella.eidos.platform.network.PacketFrameCoordinator;
import me.stella.eidos.runtime.entity.VirtualArmorStandEntity;
import me.stella.eidos.runtime.model.ArmorStandState;
import me.stella.eidos.runtime.model.EntityPosition;
import me.stella.eidos.runtime.tracking.VirtualEntityManager;
import me.stella.eidos.testsupport.FakePlatformBridge;
import me.stella.eidos.testsupport.FakeSyncDispatcher;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.function.BooleanSupplier;
import java.util.logging.Level;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.fail;

/**
 * A viewer who walks past still entities, with the spatial index refreshing and wired to the manager the way
 * the runtime wires them, ends up rendering the nearest entities.
 */
class ViewerWalkRerankTest {

    private static final int ENTITIES = 200;
    private static final int LIMIT = 50;

    private final UUID world = UUID.randomUUID();
    private FakeSyncDispatcher sync;
    private ResilientExecutionEngine engine;
    private FakePlatformBridge bridge;
    private PlayerSpatialIndex index;
    private PacketFrameCoordinator frames;
    private VirtualEntityManager manager;
    private volatile List<PlayerSnapshot> captured = List.of();
    private final List<VirtualArmorStandEntity> stands = new ArrayList<>();

    @BeforeEach
    void setUp() {
        Logger logger = Logger.getLogger("ViewerWalkRerankTest");
        logger.setLevel(Level.OFF);
        sync = new FakeSyncDispatcher();
        engine = new ResilientExecutionEngine(logger, sync, 4);
        bridge = new FakePlatformBridge();
        index = new PlayerSpatialIndex(bridge, engine, logger, 60_000L, () -> captured);
        frames = new PacketFrameCoordinator(bridge, engine, index, logger);
        manager = new VirtualEntityManager(bridge, engine, index, frames, new ClientProtocolGate(),
                LIMIT, ExecutionMode.VIRTUAL);
        index.setMovementListener(manager::markBudgetsDirty);
    }

    @AfterEach
    void tearDown() {
        manager.despawnAll();
        frames.clearAllPipelines();
        index.shutdown();
        engine.close();
        sync.close();
    }

    private boolean renders(UUID viewer, int from, int toExclusive) {
        for (int i = from; i < toExclusive; i++) {
            if (!stands.get(i).isRenderedFor(viewer)) {
                return false;
            }
        }
        return true;
    }

    private static void await(String what, BooleanSupplier condition) {
        long deadline = System.nanoTime() + 10_000_000_000L;
        while (System.nanoTime() < deadline) {
            if (condition.getAsBoolean()) {
                return;
            }
            try {
                Thread.sleep(5);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                fail("interrupted waiting for " + what);
            }
        }
        fail("timed out waiting for " + what);
    }

    @Test
    void walkingPastStillEntitiesRendersTheNearestSet() {
        UUID viewer = UUID.randomUUID();
        for (int i = 0; i < ENTITIES; i++) {
            VirtualArmorStandEntity stand = manager.createArmorStand(ScopeId.RUNTIME, 
                    EntityPosition.of(world, i * 2.0, 64, 0), ArmorStandState.DEFAULT);
            stand.addViewer(viewer);
            stands.add(stand);
        }
        // Indexed only now, so the first ranking sees every entity: an entity shown by a ranking of a partial set
        // would keep its distance margin and could stay just beyond the nearest 50.
        captured = List.of(new PlayerSnapshot(viewer, world, 0, 64, 0, bridge.createHandle(viewer)));
        index.start();
        await("viewer indexed", () -> index.point(viewer) != null);
        manager.markBudgetDirty(viewer);
        await("nearest 50 rendered at the start", () -> renders(viewer, 0, LIMIT));

        captured = List.of(new PlayerSnapshot(viewer, world, 398, 64, 0, bridge.createHandle(viewer)));
        await("nearest 50 rendered after the walk", () -> {
            index.refreshNow();
            return renders(viewer, ENTITIES - LIMIT, ENTITIES);
        });
        await("the far set is released", () -> !stands.get(0).isRenderedFor(viewer));
    }
}
