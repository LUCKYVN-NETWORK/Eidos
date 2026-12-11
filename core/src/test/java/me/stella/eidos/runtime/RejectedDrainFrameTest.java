package me.stella.eidos.runtime;

import me.stella.eidos.api.ScopeId;
import me.stella.eidos.execution.contract.EngineExecutor;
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

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.fail;

/** Removes a drain took for a frame that the executor then refused still reach the viewer at shutdown. */
class RejectedDrainFrameTest {

    private FakeSyncDispatcher sync;
    private ResilientExecutionEngine engine;
    private FakePlatformBridge bridge;
    private PlayerSpatialIndex spatialIndex;
    private PacketFrameCoordinator frames;
    private VirtualEntityManager manager;
    private final AtomicBoolean refuseFrames = new AtomicBoolean();
    private final AtomicInteger framesRefused = new AtomicInteger();
    private final UUID world = UUID.randomUUID();

    @BeforeEach
    void setUp() {
        Logger log = Logger.getLogger("RejectedDrainFrameTest");
        sync = new FakeSyncDispatcher();
        engine = new ResilientExecutionEngine(log, sync, 4);
        bridge = new FakePlatformBridge();
        spatialIndex = new PlayerSpatialIndex(bridge, engine, log);
        frames = new PacketFrameCoordinator(bridge, refusingFrames(engine), spatialIndex, log);
        manager = new VirtualEntityManager(bridge, engine, spatialIndex, frames, new ClientProtocolGate(),
                1_000, ExecutionMode.VIRTUAL);
    }

    @AfterEach
    void tearDown() {
        manager.despawnAll();
        frames.clearAllPipelines();
        spatialIndex.shutdown();
        engine.close();
        sync.close();
    }

    /** Executor that refuses frame jobs on the virtual lane while {@code refuseFrames} is set, as a shutting-down one does. */
    private EngineExecutor refusingFrames(EngineExecutor delegate) {
        return (EngineExecutor) Proxy.newProxyInstance(EngineExecutor.class.getClassLoader(),
                new Class<?>[]{EngineExecutor.class}, (proxy, method, args) -> {
                    if (refuseFrames.get() && method.getName().equals("tryExecute") && args.length == 2
                            && args[0] == ExecutionMode.VIRTUAL
                            && args[1].getClass().getSimpleName().equals("FrameJob")) {
                        framesRefused.incrementAndGet();
                        return false;
                    }
                    try {
                        return method.invoke(delegate, args);
                    } catch (InvocationTargetException e) {
                        throw e.getCause();
                    }
                });
    }

    private static void sleep(long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            fail("interrupted");
        }
    }

    private static void await(String what, BooleanSupplier condition) {
        long deadline = System.nanoTime() + 5_000_000_000L;
        while (System.nanoTime() < deadline) {
            if (condition.getAsBoolean()) {
                return;
            }
            sleep(2);
        }
        fail("timed out waiting for: " + what);
    }

    @Test
    void removesTakenByADrainWhoseFrameWasRefusedAreSentOnceByShutdown() {
        UUID viewer = UUID.randomUUID();
        HashMap<UUID, PlayerSnapshot> snapshot = new HashMap<>();
        snapshot.put(viewer, new PlayerSnapshot(viewer, world, 0, 64, 0, bridge.createHandle(viewer)));
        spatialIndex.setSnapshot(snapshot);
        List<VirtualArmorStandEntity> crowd = new ArrayList<>();
        Set<Integer> ids = new HashSet<>();
        for (int i = 0; i < 8; i++) {
            VirtualArmorStandEntity e = manager.createArmorStand(ScopeId.RUNTIME, 
                    EntityPosition.of(world, 1 + i * 0.1, 64, 0), ArmorStandState.DEFAULT);
            e.addViewer(viewer);
            crowd.add(e);
            ids.add(e.entityId());
        }
        await("crowd rendered", () -> crowd.stream().allMatch(e -> e.isRenderedFor(viewer)));
        sleep(100);
        bridge.clearDeliveries();

        refuseFrames.set(true);
        crowd.forEach(VirtualArmorStandEntity::destroy);
        await("the drain took the removes and its frame was refused", () -> framesRefused.get() > 0);
        sleep(100);
        assertEquals(0, bridge.flattenedPacketsFor(viewer).size(), "the refused frame delivered nothing");

        manager.despawnAll();

        Set<Integer> removed = new HashSet<>();
        int packets = 0;
        for (FakePlatformBridge.PacketRecord r : bridge.flattenedPacketsFor(viewer)) {
            if (r.kind().equals("REMOVE")) {
                packets++;
                for (int id : (int[]) r.detail()) {
                    removed.add(id);
                }
            }
        }
        assertEquals(ids, removed);
        assertEquals(1, packets, "shutdown sends one remove packet naming every id");
    }
}
