package me.stella.eidos.runtime;

import me.stella.eidos.api.ScopeId;
import me.stella.eidos.execution.contract.ExecutionMode;
import me.stella.eidos.execution.engine.ResilientExecutionEngine;
import me.stella.eidos.platform.bridge.ClientProtocolGate;
import me.stella.eidos.platform.network.PacketFrameCoordinator;
import me.stella.eidos.platform.spatial.PlayerSnapshot;
import me.stella.eidos.platform.spatial.PlayerSpatialIndex;
import me.stella.eidos.runtime.entity.VirtualArmorStandEntity;
import me.stella.eidos.runtime.entity.VirtualDisplayEntity;
import me.stella.eidos.runtime.entity.VirtualEntityType;
import me.stella.eidos.runtime.entity.VirtualItemEntity;
import me.stella.eidos.runtime.model.ArmorStandState;
import me.stella.eidos.runtime.model.DisplayAppearance;
import me.stella.eidos.runtime.model.EntityPosition;
import me.stella.eidos.runtime.model.TextAppearance;
import me.stella.eidos.runtime.model.Transform;
import me.stella.eidos.runtime.tracking.RelativeMoveTracker;
import me.stella.eidos.runtime.tracking.VirtualEntityManager;
import me.stella.eidos.testsupport.FakePlatformBridge;
import me.stella.eidos.testsupport.FakeSyncDispatcher;
import net.kyori.adventure.text.Component;
import org.bukkit.Material;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.*;

class VirtualEntityLifecycleTest {

    private FakeSyncDispatcher sync;
    private ResilientExecutionEngine engine;
    private FakePlatformBridge bridge;
    private PlayerSpatialIndex spatialIndex;
    private PacketFrameCoordinator frameCoordinator;
    private VirtualEntityManager manager;

    @BeforeEach
    void setUp() {
        sync = new FakeSyncDispatcher();
        engine = new ResilientExecutionEngine(Logger.getLogger("EntityTest"), sync, 4);
        bridge = new FakePlatformBridge();
        spatialIndex = new PlayerSpatialIndex(bridge, engine, Logger.getLogger("EntityTest"));
        frameCoordinator = new PacketFrameCoordinator(bridge, engine, spatialIndex, Logger.getLogger("EntityTest"));
        manager = new VirtualEntityManager(
                bridge, engine, spatialIndex, frameCoordinator, new ClientProtocolGate(),
                2, ExecutionMode.VIRTUAL
        );
    }

    @AfterEach
    void tearDown() {
        manager.despawnAll();
        frameCoordinator.clearAllPipelines();
        spatialIndex.shutdown();
        engine.close();
        sync.close();
    }

    @Test
    void allocatesDisjointEntityIdsAcrossAllVirtualTypes() {
        UUID world = UUID.randomUUID();
        EntityPosition pos = EntityPosition.of(world, 0, 64, 0);

        VirtualArmorStandEntity stand = manager.createArmorStand(ScopeId.RUNTIME, pos, ArmorStandState.DEFAULT);
        VirtualDisplayEntity display = manager.createDisplay(ScopeId.RUNTIME,
                pos, VirtualDisplayEntity.Content.text(TextAppearance.of(Component.text("t"))), Transform.IDENTITY, DisplayAppearance.DEFAULT
        );
        VirtualItemEntity item = manager.createItem(ScopeId.RUNTIME, pos, new org.bukkit.inventory.ItemStack() {
            @Override
            public org.bukkit.inventory.ItemStack clone() {
                return this;
            }
        }, false);

        Set<Integer> ids = Set.of(stand.entityId(), display.entityId(), item.entityId());
        assertEquals(3, ids.size());
        assertEquals(3, manager.activeCount());
    }

    @Test
    void enforcesDistanceSortedClientViewLimitAndPinBypass() throws Exception {
        UUID world = UUID.randomUUID();
        UUID viewer = UUID.randomUUID();
        spatialIndex.setSnapshot(Map.of(viewer, new PlayerSnapshot(viewer, world, 0, 64, 0, bridge.createHandle(viewer))));

        VirtualArmorStandEntity near = manager.createArmorStand(ScopeId.RUNTIME, EntityPosition.of(world, 5, 64, 0), ArmorStandState.DEFAULT);
        VirtualArmorStandEntity mid = manager.createArmorStand(ScopeId.RUNTIME, EntityPosition.of(world, 10, 64, 0), ArmorStandState.DEFAULT);
        VirtualArmorStandEntity far = manager.createArmorStand(ScopeId.RUNTIME, EntityPosition.of(world, 50, 64, 0), ArmorStandState.DEFAULT);

        near.addViewer(viewer);
        mid.addViewer(viewer);
        far.addViewer(viewer);

        awaitCondition(() -> near.isRenderedFor(viewer) && mid.isRenderedFor(viewer), 2000);
        assertFalse(far.isRenderedFor(viewer));

        // Pinning 'far' must render it even though limit is 2
        far.pinViewer(viewer);
        awaitCondition(() -> far.isRenderedFor(viewer), 2000);
        assertTrue(near.isRenderedFor(viewer));
        assertTrue(mid.isRenderedFor(viewer));
    }

    @Test
    void relativeMoveTrackerSwitchesBetweenRelativeAndFullSync() {
        UUID worldA = UUID.randomUUID();
        UUID worldB = UUID.randomUUID();
        RelativeMoveTracker tracker = new RelativeMoveTracker();

        UUID viewer = UUID.randomUUID();

        FakePlatformBridge.PacketRecord first = (FakePlatformBridge.PacketRecord)
                tracker.begin(bridge, 42, EntityPosition.of(worldA, 0, 64, 0), true).packetFor(viewer);
        assertEquals("POS_SYNC", first.kind());

        FakePlatformBridge.PacketRecord small = (FakePlatformBridge.PacketRecord)
                tracker.begin(bridge, 42, EntityPosition.of(worldA, 1.5, 64, 0), true).packetFor(viewer);
        assertEquals("REL_MOVE", small.kind());

        FakePlatformBridge.PacketRecord big = (FakePlatformBridge.PacketRecord)
                tracker.begin(bridge, 42, EntityPosition.of(worldA, 25.0, 64, 0), true).packetFor(viewer);
        assertEquals("POS_SYNC", big.kind());

        FakePlatformBridge.PacketRecord worldSwap = (FakePlatformBridge.PacketRecord)
                tracker.begin(bridge, 42, EntityPosition.of(worldB, 25.0, 64, 0), true).packetFor(viewer);
        assertEquals("POS_SYNC", worldSwap.kind());
    }

    @Test
    void disconnectAndWorldChangeCleanUpWithoutLeaks() throws Exception {
        UUID worldA = UUID.randomUUID();
        UUID worldB = UUID.randomUUID();
        UUID viewer = UUID.randomUUID();
        spatialIndex.setSnapshot(Map.of(viewer, new PlayerSnapshot(viewer, worldA, 0, 64, 0, bridge.createHandle(viewer))));

        VirtualDisplayEntity display = manager.createDisplay(ScopeId.RUNTIME,
                EntityPosition.of(worldA, 2, 64, 0),
                VirtualDisplayEntity.Content.text(TextAppearance.of(Component.text("Hello Eidos"))),
                Transform.IDENTITY,
                DisplayAppearance.DEFAULT
        );
        display.addViewer(viewer);
        awaitCondition(() -> display.isRenderedFor(viewer), 2000);

        // World change clears rendered state and skips spawn while in worldB
        spatialIndex.setSnapshot(Map.of(viewer, new PlayerSnapshot(viewer, worldB, 0, 64, 0, bridge.createHandle(viewer))));
        manager.handlePlayerWorldOrRespawn(viewer);
        assertFalse(display.isRenderedFor(viewer));

        // Returning to worldA re-spawns
        spatialIndex.setSnapshot(Map.of(viewer, new PlayerSnapshot(viewer, worldA, 0, 64, 0, bridge.createHandle(viewer))));
        manager.handlePlayerWorldOrRespawn(viewer);
        awaitCondition(() -> display.isRenderedFor(viewer), 2000);

        // Disconnect removes viewer from entity
        manager.handlePlayerQuit(viewer);
        assertTrue(display.logicalViewers().isEmpty());
        assertTrue(display.renderedViewers().isEmpty());
    }

    @Test
    void despawnAllSendsSingleTargetedRemovePerViewer() throws Exception {
        UUID world = UUID.randomUUID();
        UUID viewer = UUID.randomUUID();
        spatialIndex.setSnapshot(Map.of(viewer, new PlayerSnapshot(viewer, world, 0, 64, 0, bridge.createHandle(viewer))));
        manager.setClientViewLimit(10);

        Set<Integer> ids = new HashSet<>();
        for (int i = 0; i < 4; i++) {
            VirtualArmorStandEntity stand = manager.createArmorStand(ScopeId.RUNTIME, EntityPosition.of(world, i, 64, 0), ArmorStandState.DEFAULT);
            stand.addViewer(viewer);
            ids.add(stand.entityId());
        }
        awaitCondition(() -> bridge.flattenedPacketsFor(viewer).stream().filter(p -> p.kind().equals("SPAWN_AS")).count() == 4, 2000);

        bridge.clearDeliveries();
        manager.despawnAll();
        List<FakePlatformBridge.PacketRecord> removes = bridge.flattenedPacketsFor(viewer);
        assertEquals(1, removes.size());
        assertEquals("REMOVE", removes.get(0).kind());
        int[] removedIds = (int[]) removes.get(0).detail();
        assertEquals(4, removedIds.length);
        for (int id : removedIds) {
            assertTrue(ids.contains(id));
        }
        assertEquals(0, manager.activeCount());
    }

    private static void awaitCondition(java.util.function.BooleanSupplier condition, long timeoutMs) throws InterruptedException {
        long deadline = System.currentTimeMillis() + timeoutMs;
        while (!condition.getAsBoolean() && System.currentTimeMillis() < deadline) {
            Thread.sleep(10);
        }
        assertTrue(condition.getAsBoolean(), "Condition did not become true within " + timeoutMs + "ms");
    }
}
