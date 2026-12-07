package me.stella.eidos.effects.particle;

import me.stella.eidos.effects.contract.EffectTarget;
import me.stella.eidos.execution.contract.EidosExecutor;
import me.stella.eidos.execution.contract.ExecutionMode;
import me.stella.eidos.platform.network.ConnectionTrafficShaper;
import me.stella.eidos.platform.network.PacketFrameCoordinator;
import me.stella.eidos.platform.network.PacketPriority;
import me.stella.eidos.platform.bridge.PlatformBridge;
import me.stella.eidos.platform.spatial.PlayerSnapshot;
import me.stella.eidos.platform.spatial.PlayerSpatialIndex;
import me.stella.eidos.platform.network.TrafficShaperConfig;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.LongAdder;

/**
 * Packet-based particle dispatcher that rides inside open {@link PacketFrameCoordinator} frames
 * or dispatches directly on the configured {@link ExecutionMode} (default {@code VIRTUAL}).
 */
public final class PacketParticleDispatcher implements ParticleDispatcher {

    private final PlatformBridge bridge;
    private final PlayerSpatialIndex spatialIndex;
    private final EidosExecutor executor;
    private final PacketFrameCoordinator frameCoordinator;
    private final ConnectionTrafficShaper trafficShaper;
    private final ExecutionMode executionMode;
    private final LongAdder dispatchedPackets = new LongAdder();
    private volatile boolean running = true;

    public PacketParticleDispatcher(PlatformBridge bridge,
                                    PlayerSpatialIndex spatialIndex,
                                    EidosExecutor executor,
                                    PacketFrameCoordinator frameCoordinator,
                                    ExecutionMode executionMode) {
        this(bridge, spatialIndex, executor, frameCoordinator,
                frameCoordinator != null
                        ? frameCoordinator.trafficShaper()
                        : new ConnectionTrafficShaper(bridge, TrafficShaperConfig.defaults()),
                executionMode);
    }

    public PacketParticleDispatcher(PlatformBridge bridge,
                                    PlayerSpatialIndex spatialIndex,
                                    EidosExecutor executor,
                                    PacketFrameCoordinator frameCoordinator,
                                    ConnectionTrafficShaper trafficShaper,
                                    ExecutionMode executionMode) {
        this.bridge = Objects.requireNonNull(bridge, "bridge cannot be null");
        this.spatialIndex = Objects.requireNonNull(spatialIndex, "spatialIndex cannot be null");
        this.executor = Objects.requireNonNull(executor, "executor cannot be null");
        this.frameCoordinator = frameCoordinator;
        this.trafficShaper = Objects.requireNonNull(trafficShaper, "trafficShaper cannot be null");
        this.executionMode = Objects.requireNonNull(executionMode, "executionMode cannot be null");
    }

    @Override
    public CompletableFuture<Integer> dispatch(EffectTarget target, ParticleRequest request) {
        Objects.requireNonNull(target, "target cannot be null");
        Objects.requireNonNull(request, "request cannot be null");
        return switch (target) {
            case EffectTarget.Area area -> dispense(
                    area.worldId(), area.x(), area.y(), area.z(), request, area.radius()
            );
            case EffectTarget.Players players -> {
                UUID worldId = players.worldId();
                if (worldId == null) {
                    for (UUID uid : players.playerIds()) {
                        PlayerSnapshot pt = spatialIndex.point(uid);
                        if (pt != null) {
                            worldId = pt.worldId();
                            yield dispenseTo(players.playerIds(), List.of(
                                    new PositionedParticle(worldId, pt.x(), pt.y(), pt.z(), request)
                            ));
                        }
                    }
                    yield CompletableFuture.completedFuture(0);
                }
                yield dispenseTo(players.playerIds(), List.of(
                        new PositionedParticle(worldId, 0.0d, 0.0d, 0.0d, request)
                ));
            }
        };
    }

    @Override
    public CompletableFuture<Integer> dispenseBatch(UUID worldId, double x, double y, double z,
                                                    Collection<ParticleRequest> batch, double viewDistance) {
        if (!running || worldId == null || batch == null || batch.isEmpty() || viewDistance <= 0.0d) {
            return CompletableFuture.completedFuture(0);
        }
        List<ParticleRequest> requests = List.copyOf(batch);
        if (frameCoordinator != null) {
            CompletableFuture<Integer> framed = frameCoordinator.addArea(
                    worldId, x, y, z, viewDistance,
                    () -> running ? buildAreaPackets(requests, x, y, z) : List.of()
            );
            if (framed != null) {
                return framed;
            }
        }
        return executor.supply(executionMode, () -> {
            if (!running) {
                return 0;
            }
            PlayerSpatialIndex.WorldSpatialSnapshot snapshot = spatialIndex.snapshot();
            if (snapshot.size() == 0) {
                return 0;
            }
            List<UUID> viewers = snapshot.nearby(worldId, x, y, z, viewDistance);
            if (viewers.isEmpty()) {
                return 0;
            }
            List<Object> packets = buildAreaPackets(requests, x, y, z);
            if (packets.isEmpty()) {
                return 0;
            }
            List<Object> sends = bridge.coalesceBounded(packets, trafficShaper.config().maxBundlePackets());
            int estBytes = trafficShaper.estimateListBytes(packets);
            int sentPlayers = 0;
            for (UUID pid : viewers) {
                PlayerSnapshot pt = snapshot.point(pid);
                if (pt != null && pt.connectionHandle() != null && bridge.isHandleConnected(pt.connectionHandle())) {
                    if (!trafficShaper.allowCosmetic(pid, pt.connectionHandle(), packets.size(), estBytes)) {
                        continue;
                    }
                    trafficShaper.deliverPreCoalesced(pid, pt.connectionHandle(), sends, PacketPriority.COSMETIC);
                    dispatchedPackets.add(packets.size());
                    sentPlayers++;
                }
            }
            return sentPlayers;
        });
    }

    @Override
    public CompletableFuture<Integer> dispenseTo(Collection<UUID> recipients, Collection<PositionedParticle> batch) {
        if (!running || recipients == null || recipients.isEmpty() || batch == null || batch.isEmpty()) {
            return CompletableFuture.completedFuture(0);
        }
        List<UUID> targetsCopy = List.copyOf(recipients);
        List<PositionedParticle> itemsCopy = List.copyOf(batch);
        if (frameCoordinator != null && frameCoordinator.isFrameOpen()) {
            return dispenseToFramed(targetsCopy, itemsCopy);
        }
        return executor.supply(executionMode, () -> {
            if (!running) {
                return 0;
            }
            PlayerSpatialIndex.WorldSpatialSnapshot snapshot = spatialIndex.snapshot();
            if (snapshot.size() == 0) {
                return 0;
            }
            List<PlayerSnapshot> viewers = new ArrayList<>(targetsCopy.size());
            for (UUID uid : targetsCopy) {
                if (uid == null) {
                    continue;
                }
                PlayerSnapshot pt = snapshot.point(uid);
                if (pt != null && pt.connectionHandle() != null && bridge.isHandleConnected(pt.connectionHandle())) {
                    viewers.add(pt);
                }
            }
            if (viewers.isEmpty()) {
                return 0;
            }
            Map<UUID, List<Object>> rawByWorld = new HashMap<>();
            for (PositionedParticle item : itemsCopy) {
                if (!item.request().isValid()) {
                    continue;
                }
                ParticleRequest r = item.request();
                Object pkt = bridge.createParticlePacket(
                        r.particle(), r.data(), r.overrideLimiter(), r.alwaysShow(),
                        item.x(), item.y(), item.z(), r.dx(), r.dy(), r.dz(), r.speed(), r.count()
                );
                if (pkt != null) {
                    rawByWorld.computeIfAbsent(item.worldId(), ignored -> new ArrayList<>()).add(pkt);
                }
            }
            if (rawByWorld.isEmpty()) {
                return 0;
            }
            int maxBundle = trafficShaper.config().maxBundlePackets();
            Map<UUID, List<Object>> coalescedByWorld = new HashMap<>(rawByWorld.size() * 2);
            Map<UUID, Integer> rawCountByWorld = new HashMap<>(rawByWorld.size() * 2);
            Map<UUID, Integer> bytesByWorld = new HashMap<>(rawByWorld.size() * 2);
            for (Map.Entry<UUID, List<Object>> entry : rawByWorld.entrySet()) {
                List<Object> worldPackets = entry.getValue();
                coalescedByWorld.put(entry.getKey(), bridge.coalesceBounded(worldPackets, maxBundle));
                rawCountByWorld.put(entry.getKey(), worldPackets.size());
                bytesByWorld.put(entry.getKey(), trafficShaper.estimateListBytes(worldPackets));
            }
            int sentPlayers = 0;
            for (PlayerSnapshot viewer : viewers) {
                List<Object> sends = coalescedByWorld.get(viewer.worldId());
                if (sends != null && !sends.isEmpty()) {
                    int rawCount = rawCountByWorld.get(viewer.worldId());
                    int estBytes = bytesByWorld.get(viewer.worldId());
                    if (!trafficShaper.allowCosmetic(viewer.playerId(), viewer.connectionHandle(), rawCount, estBytes)) {
                        continue;
                    }
                    trafficShaper.deliverPreCoalesced(viewer.playerId(), viewer.connectionHandle(), sends, PacketPriority.COSMETIC);
                    dispatchedPackets.add(rawCount);
                    sentPlayers++;
                }
            }
            return sentPlayers;
        });
    }

    private CompletableFuture<Integer> dispenseToFramed(List<UUID> recipients, List<PositionedParticle> items) {
        Map<UUID, List<PositionedParticle>> byWorld = new LinkedHashMap<>();
        for (PositionedParticle item : items) {
            if (item != null) {
                byWorld.computeIfAbsent(item.worldId(), ignored -> new ArrayList<>()).add(item);
            }
        }
        CompletableFuture<Integer> total = CompletableFuture.completedFuture(0);
        for (Map.Entry<UUID, List<PositionedParticle>> entry : byWorld.entrySet()) {
            List<PositionedParticle> worldItems = entry.getValue();
            CompletableFuture<Integer> reached = frameCoordinator.addTargeted(
                    recipients, entry.getKey(), () -> running ? buildTargetedPackets(worldItems) : List.of()
            );
            if (reached != null) {
                total = total.thenCombine(reached, Integer::sum);
            }
        }
        return total;
    }

    private List<Object> buildAreaPackets(List<ParticleRequest> requests, double x, double y, double z) {
        List<Object> packets = new ArrayList<>(requests.size());
        for (ParticleRequest r : requests) {
            if (r == null || !r.isValid()) {
                continue;
            }
            Object pkt = bridge.createParticlePacket(
                    r.particle(), r.data(), r.overrideLimiter(), r.alwaysShow(),
                    x, y, z, r.dx(), r.dy(), r.dz(), r.speed(), r.count()
            );
            if (pkt != null) {
                packets.add(pkt);
            }
        }
        return packets;
    }

    private List<Object> buildTargetedPackets(List<PositionedParticle> items) {
        List<Object> packets = new ArrayList<>(items.size());
        for (PositionedParticle item : items) {
            ParticleRequest r = item.request();
            if (!r.isValid()) {
                continue;
            }
            Object pkt = bridge.createParticlePacket(
                    r.particle(), r.data(), r.overrideLimiter(), r.alwaysShow(),
                    item.x(), item.y(), item.z(), r.dx(), r.dy(), r.dz(), r.speed(), r.count()
            );
            if (pkt != null) {
                packets.add(pkt);
            }
        }
        return packets;
    }

    @Override
    public long dispatchedPackets() {
        return dispatchedPackets.sum();
    }

    @Override
    public void shutdown() {
        running = false;
    }
}
