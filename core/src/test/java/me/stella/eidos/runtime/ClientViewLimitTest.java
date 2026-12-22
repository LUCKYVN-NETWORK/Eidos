package me.stella.eidos.runtime;

import me.stella.eidos.api.ScopeId;
import me.stella.eidos.execution.contract.ExecutionMode;
import me.stella.eidos.execution.engine.ResilientExecutionEngine;
import me.stella.eidos.platform.bridge.ClientProtocolGate;
import me.stella.eidos.platform.network.PacketFrameCoordinator;
import me.stella.eidos.platform.spatial.PlayerSnapshot;
import me.stella.eidos.platform.spatial.PlayerSpatialIndex;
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
import java.util.Map;
import java.util.UUID;
import java.util.function.BooleanSupplier;
import java.util.logging.Level;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.fail;

/** Without a cap every entity in range is shown; with one, only the nearest are. */
class ClientViewLimitTest {

    private static final int ENTITIES = 120;

    private FakeSyncDispatcher sync;
    private ResilientExecutionEngine engine;
    private FakePlatformBridge bridge;
    private PlayerSpatialIndex spatialIndex;
    private PacketFrameCoordinator frameCoordinator;
    private VirtualEntityManager manager;
    private final UUID world = UUID.randomUUID();
    private UUID viewer;
    private final List<VirtualArmorStandEntity> stands = new ArrayList<>();

    @BeforeEach
    void setUp() {
        Logger log = Logger.getLogger("ClientViewLimitTest");
        log.setLevel(Level.OFF);
        sync = new FakeSyncDispatcher();
        engine = new ResilientExecutionEngine(log, sync, 4);
        bridge = new FakePlatformBridge();
        spatialIndex = new PlayerSpatialIndex(bridge, engine, log);
        frameCoordinator = new PacketFrameCoordinator(bridge, engine, spatialIndex, log);
        viewer = UUID.randomUUID();
    }

    @AfterEach
    void tearDown() {
        manager.despawnAll();
        frameCoordinator.clearAllPipelines();
        spatialIndex.shutdown();
        engine.close();
        sync.close();
    }

    /**
     * The viewer is indexed only after every entity is registered. Otherwise a drain running during the setup can
     * rank a partial set, and the distance margin of already shown entities then keeps one just beyond the cap.
     */
    private void start(int limit) {
        manager = new VirtualEntityManager(bridge, engine, spatialIndex, frameCoordinator, new ClientProtocolGate(),
                limit, ExecutionMode.VIRTUAL);
        for (int i = 0; i < ENTITIES; i++) {
            VirtualArmorStandEntity stand = manager.createArmorStand(ScopeId.RUNTIME, 
                    EntityPosition.of(world, 1 + i * 0.5, 64, 0), ArmorStandState.DEFAULT);
            stand.addViewer(viewer);
            stands.add(stand);
        }
        spatialIndex.setSnapshot(Map.of(viewer, new PlayerSnapshot(viewer, world, 0, 64, 0, bridge.createHandle(viewer))));
        manager.markBudgetDirty(viewer);
    }

    private int rendered() {
        int n = 0;
        for (VirtualArmorStandEntity stand : stands) {
            if (stand.isRenderedFor(viewer)) {
                n++;
            }
        }
        return n;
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
    void zeroShowsEveryEntityInRange() {
        start(0);
        await("all entities rendered without a cap", () -> rendered() == ENTITIES);
        assertEquals(0, manager.clientViewLimit());
    }

    @Test
    void negativeIsTheSameAsZero() {
        start(-3);
        await("all entities rendered", () -> rendered() == ENTITIES);
    }

    @Test
    void aPositiveCapKeepsOnlyTheNearest() {
        start(50);
        await("the cap is reached", () -> rendered() == 50);
        for (int i = 0; i < 50; i++) {
            assertEquals(true, stands.get(i).isRenderedFor(viewer), "entity " + i + " is among the nearest");
        }
    }

    @Test
    void liftingTheCapShowsTheHiddenEntities() {
        start(50);
        await("the cap is reached", () -> rendered() == 50);
        manager.setClientViewLimit(0);
        await("every entity shown once the cap is lifted", () -> rendered() == ENTITIES);

        manager.setClientViewLimit(10);
        await("the nearest ten remain", () -> rendered() == 10);
    }
}
