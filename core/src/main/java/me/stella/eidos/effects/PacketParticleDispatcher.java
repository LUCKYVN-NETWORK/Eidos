package me.stella.eidos.effects;

import me.stella.eidos.execution.EidosExecutor;
import me.stella.eidos.execution.ExecutionMode;
import me.stella.eidos.platform.PacketFrameCoordinator;
import me.stella.eidos.platform.PlatformBridge;
import me.stella.eidos.platform.PlayerSnapshot;
import me.stella.eidos.platform.PlayerSpatialIndex;

import java.util.ArrayList;
import java.util.Collection;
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
    private final ExecutionMode executionMode;
    private final LongAdder dispatchedPackets = new LongAdder();
    private volatile boolean running = true;

    public PacketParticleDispatcher(PlatformBridge bridge,
                                    PlayerSpatialIndex spatialIndex,
                                    EidosExecutor executor,
                                    PacketFrameCoordinator frameCoordinator,
                                    ExecutionMode executionMode) {
        this.bridge = Objects.requireNonNull(bridge, "bridge cannot be null");
        this.spatialIndex = Objects.requireNonNull(spatialIndex, "spatialIndex cannot be null");
        this.executor = Objects.requireNonNull(executor, "executor cannot be null");
        this.frameCoordinator = frameCoordinator;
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
            List<Object> sends = bridge.coalesce(packets);
            int sentPlayers = 0;
            for (UUID pid : viewers) {
                PlayerSnapshot pt = snapshot.point(pid);
                if (pt != null && pt.connectionHandle() != null && bridge.isHandleConnected(pt.connectionHandle())) {
                    bridge.sendPacketsToHandle(pt.connectionHandle(), sends);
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
            record WorldPacket(UUID worldId, Object packet) {
            }
            List<WorldPacket> built = new ArrayList<>(itemsCopy.size());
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
                    built.add(new WorldPacket(item.worldId(), pkt));
                }
            }
            if (built.isEmpty()) {
                return 0;
            }
            int sentPlayers = 0;
            for (PlayerSnapshot viewer : viewers) {
                List<Object> own = new ArrayList<>(built.size());
                for (WorldPacket wp : built) {
                    if (viewer.worldId().equals(wp.worldId())) {
                        own.add(wp.packet());
                    }
                }
                if (!own.isEmpty()) {
                    bridge.sendPacketsToHandle(viewer.connectionHandle(), bridge.coalesce(own));
                    dispatchedPackets.add(own.size());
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
