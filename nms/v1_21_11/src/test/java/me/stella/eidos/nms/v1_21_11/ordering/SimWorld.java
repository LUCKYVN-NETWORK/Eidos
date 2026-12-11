package me.stella.eidos.nms.v1_21_11.ordering;

import me.stella.eidos.api.ScopeId;
import me.stella.eidos.execution.contract.ExecutionMode;
import me.stella.eidos.execution.engine.ResilientExecutionEngine;
import me.stella.eidos.nms.v1_21_11.PaperBridge2111;
import me.stella.eidos.nms.v1_21_11.testsupport.ServerLibs;
import me.stella.eidos.platform.bridge.ClientProtocolGate;
import me.stella.eidos.platform.bridge.PlatformBridge;
import me.stella.eidos.platform.network.PacketFrameCoordinator;
import me.stella.eidos.platform.spatial.PlayerSnapshot;
import me.stella.eidos.platform.spatial.PlayerSpatialIndex;
import me.stella.eidos.runtime.entity.VirtualArmorStandEntity;
import me.stella.eidos.runtime.model.ArmorStandState;
import me.stella.eidos.runtime.model.EntityPosition;
import me.stella.eidos.runtime.tracking.VirtualEntityManager;
import net.minecraft.network.protocol.game.ClientboundSetEntityDataPacket;
import net.minecraft.network.syncher.SynchedEntityData;
import net.minecraft.world.phys.Vec3;

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.LongAdder;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * The real core stack (engine, spatial index, frame coordinator, entity manager, armor stand entities) on top of
 * the REAL 1.21.11 packet constructors of {@link PaperBridge2111}. Only the connection is simulated: a handle's
 * sends are applied, in arrival order, to a {@link RealClient}.
 */
final class SimWorld implements AutoCloseable {

    static void boot() {
        ServerLibs.bootRegistries();
    }

    record Handle(UUID id) {
    }

    final PaperBridge2111 real;
    final PlatformBridge bridge;
    final UUID world = UUID.randomUUID();
    final Map<UUID, RealClient> clients = new ConcurrentHashMap<>();
    final LongAdder coalesceCalls = new LongAdder();
    final LongAdder sendCalls = new LongAdder();

    final FakeSyncDispatcher sync = new FakeSyncDispatcher();
    final ResilientExecutionEngine engine;
    final PlayerSpatialIndex spatialIndex;
    final PacketFrameCoordinator frames;
    final VirtualEntityManager manager;
    private final Map<UUID, PlayerSnapshot> snapshot = new HashMap<>();

    SimWorld() {
        boot();
        Logger log = Logger.getLogger("ordering-sim");
        log.setLevel(Level.WARNING);
        real = new PaperBridge2111();
        InvocationHandler handler = (proxy, method, args) -> {
            switch (method.getName()) {
                case "isHandleConnected", "isHandleWritable":
                    return args[0] instanceof Handle;
                case "pendingOutboundBytes":
                    return -1L;
                case "estimatePacketBytes":
                    return 64;
                case "sendPacketToHandle":
                    sendCalls.increment();
                    clients.get(((Handle) args[0]).id()).receive(args[1]);
                    return null;
                case "sendPacketsToHandle":
                    for (Object packet : (List<?>) args[1]) {
                        sendCalls.increment();
                        clients.get(((Handle) args[0]).id()).receive(packet);
                    }
                    return null;
                case "coalesceBounded", "coalesce":
                    coalesceCalls.increment();
                    break;
                default:
                    break;
            }
            try {
                return method.invoke(real, args);
            } catch (InvocationTargetException e) {
                throw e.getCause();
            }
        };
        bridge = (PlatformBridge) Proxy.newProxyInstance(
                PlatformBridge.class.getClassLoader(), new Class<?>[]{PlatformBridge.class}, handler);
        engine = new ResilientExecutionEngine(log, sync, 4);
        spatialIndex = new PlayerSpatialIndex(bridge, engine, log);
        frames = new PacketFrameCoordinator(bridge, engine, spatialIndex, log);
        manager = new VirtualEntityManager(bridge, engine, spatialIndex, frames, new ClientProtocolGate(),
                1000, ExecutionMode.VIRTUAL);
    }

    synchronized UUID viewer() {
        UUID v = UUID.randomUUID();
        clients.put(v, new RealClient());
        snapshot.put(v, new PlayerSnapshot(v, world, 0, 64, 0, new Handle(v)));
        spatialIndex.setSnapshot(new HashMap<>(snapshot));
        return v;
    }

    EntityPosition at(double x, double y, double z) {
        return EntityPosition.of(world, x, y, z);
    }

    /** Creates an entity wanted by {@code viewers} and waits until each client shows it. */
    VirtualArmorStandEntity entity(double x, double y, double z, ArmorStandState state, UUID... viewers) {
        VirtualArmorStandEntity e = manager.createArmorStand(ScopeId.RUNTIME, at(x, y, z), state);
        for (UUID v : viewers) {
            e.addViewer(v);
        }
        for (UUID v : viewers) {
            awaitTrue("render " + v, () -> e.isRenderedFor(v) && clients.get(v).has(e.entityId()));
        }
        quiesce();
        return e;
    }

    static void awaitTrue(String what, java.util.function.BooleanSupplier condition) {
        long deadline = System.nanoTime() + 5_000_000_000L;
        while (System.nanoTime() < deadline) {
            if (condition.getAsBoolean()) {
                return;
            }
            try {
                Thread.sleep(2);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException(interrupted);
            }
        }
        throw new IllegalStateException("timed out waiting for " + what);
    }

    /** Waits until no client has received anything for {@code quietMillis}. */
    void quiesce(long quietMillis) {
        long begun = System.nanoTime();
        long deadline = System.nanoTime() + 20_000_000_000L;
        while (System.nanoTime() < deadline) {
            boolean quiet = true;
            for (RealClient c : clients.values()) {
                if (c.millisSinceLastReceive() < quietMillis) {
                    quiet = false;
                    break;
                }
            }
            if (quiet && (System.nanoTime() - begun) / 1_000_000L >= quietMillis) {
                return;
            }
            try {
                Thread.sleep(10);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                return;
            }
        }
    }

    void quiesce() {
        quiesce(150L);
    }

    /** Distance between the viewer's client position and the server position; NaN when the client lacks the entity. */
    double positionError(UUID viewer, VirtualArmorStandEntity e) {
        Vec3 client = clients.get(viewer).position(e.entityId());
        if (client == null) {
            return Double.NaN;
        }
        EntityPosition p = e.position();
        return client.distanceTo(new Vec3(p.x(), p.y(), p.z()));
    }

    /** Number of metadata fields on the viewer's client that differ from what the server state encodes. */
    int metaMismatch(UUID viewer, VirtualArmorStandEntity e) {
        Map<Integer, String> client = clients.get(viewer).meta(e.entityId());
        if (client == null) {
            return -1;
        }
        Map<Integer, String> truth = truthMeta(e.entityId(), e.state());
        int diff = 0;
        for (Map.Entry<Integer, String> entry : truth.entrySet()) {
            if (!entry.getValue().equals(client.get(entry.getKey()))) {
                diff++;
            }
        }
        return diff;
    }

    Map<Integer, String> truthMeta(int entityId, ArmorStandState state) {
        Map<Integer, String> out = new TreeMap<>();
        for (Object packet : real.createArmorStandMetadataPackets(entityId, state)) {
            for (SynchedEntityData.DataValue<?> value : ((ClientboundSetEntityDataPacket) packet).packedItems()) {
                out.put(value.id(), RealClient.describe(value.value()));
            }
        }
        return out;
    }

    @Override
    public void close() {
        manager.despawnAll();
        frames.clearAllPipelines();
        spatialIndex.shutdown();
        engine.close();
        sync.close();
    }
}
