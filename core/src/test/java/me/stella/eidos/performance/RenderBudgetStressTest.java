package me.stella.eidos.performance;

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

import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Queue;
import java.util.Random;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicReferenceArray;
import java.util.concurrent.atomic.LongAdder;
import java.util.concurrent.locks.ReentrantReadWriteLock;
import java.util.logging.Handler;
import java.util.logging.Level;
import java.util.logging.LogRecord;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Concurrency stress for render-budget bookkeeping: eight threads mix viewer, position, pin, destroy, create and
 * viewer quit/rejoin operations on a shared entity pool, then the system quiesces and the end state must hold the
 * ghost-entity invariants and agree with what the viewers' clients were sent.
 */
class RenderBudgetStressTest {

    private static final int THREADS = 8;
    private static final int POOL = 100;
    private static final int VIEWERS = 16;
    /** Viewers below this index never quit mid-run, so their client view can be compared with server state. */
    private static final int STABLE_VIEWERS = 12;
    private static final int VIEW_LIMIT = 10;
    private static final long RUN_MILLIS = 3_000L;
    private static final long QUIET_MILLIS = 300L;
    private static final long QUIESCE_TIMEOUT_MILLIS = 30_000L;

    private final Queue<String> problems = new ConcurrentLinkedQueue<>();
    private final Logger log = Logger.getLogger("RenderBudgetStressTest");
    private final Handler problemHandler = new Handler() {
        @Override
        public void publish(LogRecord record) {
            if (record.getLevel().intValue() >= Level.WARNING.intValue() || record.getThrown() != null) {
                problems.add("log " + record.getLevel() + ": " + record.getMessage()
                        + (record.getThrown() == null ? "" : " / " + record.getThrown()));
            }
        }

        @Override
        public void flush() {
        }

        @Override
        public void close() {
        }
    };

    private FakeSyncDispatcher sync;
    private ResilientExecutionEngine engine;
    private FakePlatformBridge bridge;
    private PlayerSpatialIndex spatialIndex;
    private final Object spatialLock = new Object();
    private final List<PlayerSnapshot> spatialPoints = new ArrayList<>();
    private PacketFrameCoordinator frameCoordinator;
    private VirtualEntityManager manager;
    private final UUID world = UUID.randomUUID();
    /** Entities spread over +-spread blocks; the render range applies only when {@code range} is above zero. */
    private double spread = 20;
    private double range = 0;
    private final List<UUID> viewers = new ArrayList<>();
    private final List<VirtualArmorStandEntity> everCreated = new CopyOnWriteArrayList<>();
    private final AtomicReferenceArray<VirtualArmorStandEntity> pool = new AtomicReferenceArray<>(POOL);
    private final ReentrantReadWriteLock[] viewerLocks = new ReentrantReadWriteLock[VIEWERS];
    private final boolean[] online = new boolean[VIEWERS]; // guarded by viewerLocks[i]

    @BeforeEach
    void setUp() {
        log.setUseParentHandlers(false);
        log.addHandler(problemHandler);
        sync = new FakeSyncDispatcher();
        engine = new ResilientExecutionEngine(log, sync, 8);
        bridge = new FakePlatformBridge();
        spatialIndex = new PlayerSpatialIndex(bridge, engine, log);
        frameCoordinator = new PacketFrameCoordinator(bridge, engine, spatialIndex, log);
        manager = new VirtualEntityManager(bridge, engine, spatialIndex, frameCoordinator, new ClientProtocolGate(),
                VIEW_LIMIT, ExecutionMode.VIRTUAL);
        Map<UUID, PlayerSnapshot> snapshot = new HashMap<>();
        Random placement = new Random(7);
        for (int i = 0; i < VIEWERS; i++) {
            UUID v = UUID.randomUUID();
            viewers.add(v);
            viewerLocks[i] = new ReentrantReadWriteLock();
            online[i] = true;
            PlayerSnapshot point = new PlayerSnapshot(v, world, placement.nextDouble() * 20 - 10, 64,
                    placement.nextDouble() * 20 - 10, bridge.createHandle(v));
            spatialPoints.add(point);
            snapshot.put(v, point);
        }
        spatialIndex.setSnapshot(snapshot);
    }

    @AfterEach
    void tearDown() {
        log.removeHandler(problemHandler);
        manager.despawnAll();
        frameCoordinator.clearAllPipelines();
        spatialIndex.shutdown();
        engine.close();
        sync.close();
    }

    @Test
    void invariantsHoldAfterConcurrentChurnSeed1() throws Exception {
        runScenario(1L);
    }

    @Test
    void invariantsHoldAfterConcurrentChurnSeed2() throws Exception {
        runScenario(20_240_607L);
    }

    @Test
    void invariantsHoldAfterConcurrentChurnSeed3() throws Exception {
        runScenario(0x5EEDL);
    }

    @Test
    void invariantsHoldWithRenderRangeAndViewerTeleportsSeed1() throws Exception {
        runRangeScenario(1L);
    }

    @Test
    void invariantsHoldWithRenderRangeAndViewerTeleportsSeed2() throws Exception {
        runRangeScenario(20_240_607L);
    }

    @Test
    void invariantsHoldWithRenderRangeAndViewerTeleportsSeed3() throws Exception {
        runRangeScenario(0x5EEDL);
    }

    private void runRangeScenario(long seed) throws Exception {
        spread = 250;
        range = 100;
        manager.setRenderRange(range);
        // Start the viewers spread out too, so the range splits each viewer's entities from the first operation.
        Random placement = new Random(seed);
        synchronized (spatialLock) {
            Map<UUID, PlayerSnapshot> next = new HashMap<>();
            for (int i = 0; i < VIEWERS; i++) {
                PlayerSnapshot moved = new PlayerSnapshot(viewers.get(i), world, (placement.nextDouble() * 2 - 1) * spread,
                        64, (placement.nextDouble() * 2 - 1) * spread, bridge.createHandle(viewers.get(i)));
                spatialPoints.set(i, moved);
                next.put(viewers.get(i), moved);
            }
            spatialIndex.setSnapshot(next);
        }
        runScenario(seed);
    }

    private EntityPosition randomPosition(Random random) {
        return EntityPosition.of(world, (random.nextDouble() * 2 - 1) * spread, 64, (random.nextDouble() * 2 - 1) * spread);
    }

    private VirtualArmorStandEntity create(Random random) {
        VirtualArmorStandEntity e = manager.createArmorStand(ScopeId.RUNTIME, randomPosition(random), ArmorStandState.DEFAULT);
        everCreated.add(e);
        return e;
    }

    private void worker(int index, long seed, long endNanos, LongAdder ops, CountDownLatch start) {
        Random random = new Random(seed * 31 + index);
        try {
            start.await();
            while (System.nanoTime() < endNanos) {
                try {
                    oneOperation(random);
                    ops.increment();
                } catch (Throwable t) {
                    problems.add("worker " + index + " threw " + t);
                }
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private void oneOperation(Random random) {
        int slot = random.nextInt(POOL);
        int viewerIndex = random.nextInt(VIEWERS);
        UUID viewer = viewers.get(viewerIndex);
        VirtualArmorStandEntity entity = pool.get(slot);
        int roll = random.nextInt(100);
        if (roll < 28) {
            withOnlineViewer(viewerIndex, () -> entity.addViewer(viewer));
        } else if (roll < 40) {
            entity.removeViewer(viewer);
        } else if (roll < 68) {
            entity.setPosition(randomPosition(random));
        } else if (roll < 76) {
            withOnlineViewer(viewerIndex, () -> entity.pinViewer(viewer));
        } else if (roll < 84) {
            entity.unpinViewer(viewer);
        } else if (roll < 90) {
            entity.destroy();
        } else if (range > 0 && roll < 93) {
            teleportViewer(viewerIndex, random);
        } else if (roll < 96) {
            VirtualArmorStandEntity replacement = create(random);
            VirtualArmorStandEntity old = pool.getAndSet(slot, replacement);
            if (old != null && random.nextBoolean()) {
                old.destroy();
            }
            for (int i = 0; i < 3; i++) {
                int vi = random.nextInt(VIEWERS);
                UUID v = viewers.get(vi);
                withOnlineViewer(vi, () -> replacement.addViewer(v));
            }
        } else if (roll < 98) {
            quit(STABLE_VIEWERS + random.nextInt(VIEWERS - STABLE_VIEWERS));
        } else {
            rejoin(STABLE_VIEWERS + random.nextInt(VIEWERS - STABLE_VIEWERS));
        }
    }

    /** Runs the action only while the viewer is online; a quit cannot interleave with the action itself. */
    private void withOnlineViewer(int viewerIndex, Runnable action) {
        ReentrantReadWriteLock.ReadLock lock = viewerLocks[viewerIndex].readLock();
        lock.lock();
        try {
            if (online[viewerIndex]) {
                action.run();
            }
        } finally {
            lock.unlock();
        }
    }

    private void quit(int viewerIndex) {
        ReentrantReadWriteLock.WriteLock lock = viewerLocks[viewerIndex].writeLock();
        lock.lock();
        try {
            if (!online[viewerIndex]) {
                return;
            }
            online[viewerIndex] = false;
            UUID viewer = viewers.get(viewerIndex);
            removeFromSpatialIndex(viewer); // as BukkitLifecycleBridge does first, so no pipeline is recreated
            manager.handlePlayerQuit(viewer);
            frameCoordinator.forgetViewer(viewer);
        } finally {
            lock.unlock();
        }
    }

    private void rejoin(int viewerIndex) {
        ReentrantReadWriteLock.WriteLock lock = viewerLocks[viewerIndex].writeLock();
        lock.lock();
        try {
            addToSpatialIndex(viewerIndex);
            online[viewerIndex] = true;
        } finally {
            lock.unlock();
        }
    }

    /** Moves an online viewer to a random point and marks it dirty, as a teleport event does. */
    private void teleportViewer(int viewerIndex, Random random) {
        double x = (random.nextDouble() * 2 - 1) * spread;
        double z = (random.nextDouble() * 2 - 1) * spread;
        withOnlineViewer(viewerIndex, () -> {
            UUID viewer = viewers.get(viewerIndex);
            synchronized (spatialLock) {
                PlayerSnapshot moved = new PlayerSnapshot(viewer, world, x, 64, z, bridge.createHandle(viewer));
                spatialPoints.set(viewerIndex, moved);
                Map<UUID, PlayerSnapshot> next = new HashMap<>(spatialIndex.snapshot().byPlayer());
                next.put(viewer, moved);
                spatialIndex.setSnapshot(next);
            }
            manager.markBudgetDirty(viewer);
        });
    }

    private void removeFromSpatialIndex(UUID viewer) {
        synchronized (spatialLock) {
            spatialIndex.removePlayer(viewer);
        }
    }

    private void addToSpatialIndex(int viewerIndex) {
        synchronized (spatialLock) {
            Map<UUID, PlayerSnapshot> next = new HashMap<>(spatialIndex.snapshot().byPlayer());
            next.put(viewers.get(viewerIndex), spatialPoints.get(viewerIndex));
            spatialIndex.setSnapshot(next);
        }
    }

    @SuppressWarnings("unchecked")
    private boolean hasPipeline(UUID viewer) {
        try {
            // PacketFrameCoordinator has no pipeline presence accessor; read its private map.
            Field field = PacketFrameCoordinator.class.getDeclaredField("pipelines");
            field.setAccessible(true);
            return ((Map<UUID, ?>) field.get(frameCoordinator)).containsKey(viewer);
        } catch (ReflectiveOperationException e) {
            throw new AssertionError(e);
        }
    }

    /** Fingerprint of everything observable; unchanged for {@link #QUIET_MILLIS} means the system settled. */
    private long signature() {
        long h = bridge.deliveries().size() * 1_000_003L;
        for (VirtualArmorStandEntity e : everCreated) {
            int local = 0;
            for (UUID v : viewers) {
                local = local * 3 + (e.isRenderedFor(v) ? 1 : 0) + (e.isDesiredFor(v) ? 2 : 0);
            }
            h = h * 31 + local + (e.isDestroyed() ? 7 : 0);
        }
        return h;
    }

    private void quiesce() throws InterruptedException {
        long deadline = System.nanoTime() + QUIESCE_TIMEOUT_MILLIS * 1_000_000L;
        long last = signature();
        long stableSince = System.nanoTime();
        while (System.nanoTime() < deadline) {
            Thread.sleep(25);
            long now = signature();
            if (now != last) {
                last = now;
                stableSince = System.nanoTime();
            } else if ((System.nanoTime() - stableSince) / 1_000_000L >= QUIET_MILLIS) {
                return;
            }
        }
        problems.add("did not quiesce within " + QUIESCE_TIMEOUT_MILLIS + " ms");
    }

    /** Entity ids a client believes exist: spawned minus removed, in delivery order. */
    private Set<Integer> clientView(UUID viewer) {
        Set<Integer> spawned = new HashSet<>();
        for (FakePlatformBridge.PacketRecord record : bridge.flattenedPacketsFor(viewer)) {
            switch (record.kind()) {
                case "SPAWN_AS" -> spawned.add(record.entityId());
                case "REMOVE" -> {
                    for (int id : (int[]) record.detail()) {
                        spawned.remove(id);
                    }
                }
                default -> {
                }
            }
        }
        return spawned;
    }

    /**
     * Settled-state checks against what the viewer is supposed to see, not only against what the server
     * believes it sent: desired and rendered agree, rendered implies logical, pinned entities are rendered,
     * the unpinned rendered count is exactly the view limit (or every eligible entity), and each connected
     * viewer's packet log orders spawn before updates and ends on a spawn exactly for rendered entities.
     */
    private void checkWantedState(List<String> violations) {
        for (int vi = 0; vi < VIEWERS; vi++) {
            if (!online[vi]) {
                continue;
            }
            UUID v = viewers.get(vi);
            int unpinnedRendered = 0;
            int unpinnedEligible = 0;
            int inRange = 0;
            int inBand = 0;
            int bandRendered = 0;
            for (VirtualArmorStandEntity e : everCreated) {
                boolean rendered = e.isRenderedFor(v);
                boolean desired = e.isDesiredFor(v);
                boolean logical = e.logicalViewers().contains(v);
                if (desired != rendered) {
                    violations.add("desired=" + desired + " rendered=" + rendered + " for entity " + e.entityId()
                            + " viewer " + vi + " destroyed=" + e.isDestroyed());
                }
                if (rendered && !logical) {
                    violations.add("entity " + e.entityId() + " rendered for non-logical viewer " + vi);
                }
                if (e.isDestroyed() || !logical || !e.isVisible()) {
                    continue;
                }
                if (e.isPinnedFor(v)) {
                    if (!rendered) {
                        violations.add("pinned entity " + e.entityId() + " not rendered for viewer " + vi);
                    }
                } else if (range > 0) {
                    PlayerSnapshot at = spatialIndex.point(v);
                    double dx = e.position().x() - at.x();
                    double dz = e.position().z() - at.z();
                    double horizontalSq = dx * dx + dz * dz;
                    double exit = range; // no exit margin: an entity leaves as soon as it is beyond the range
                    if (horizontalSq <= range * range) {
                        inRange++;
                    } else if (horizontalSq <= exit * exit) {
                        inBand++;
                    }
                    if (rendered) {
                        unpinnedRendered++;
                        if (horizontalSq > exit * exit) {
                            violations.add("entity " + e.entityId() + " rendered for viewer " + vi
                                    + " beyond the range, horizontal " + Math.sqrt(horizontalSq));
                        }
                        if (horizontalSq > range * range) {
                            bandRendered++;
                        }
                    }
                } else {
                    unpinnedEligible++;
                    if (rendered) {
                        unpinnedRendered++;
                    }
                }
            }
            if (range > 0) {
                int lowest = Math.min(VIEW_LIMIT, inRange);
                int highest = Math.min(VIEW_LIMIT, inRange + bandRendered);
                if (unpinnedRendered < lowest || unpinnedRendered > highest) {
                    violations.add("viewer " + vi + " renders " + unpinnedRendered + " unpinned entities, expected "
                            + lowest + ".." + highest + " (in range " + inRange + ", in margin " + inBand + ")");
                }
                if (vi < STABLE_VIEWERS) {
                    checkPacketOrder(vi, v, violations);
                }
                continue;
            }
            int expected = Math.min(VIEW_LIMIT, unpinnedEligible);
            if (unpinnedRendered != expected) {
                violations.add("viewer " + vi + " renders " + unpinnedRendered + " unpinned entities, expected "
                        + expected + " (eligible " + unpinnedEligible + ")");
            }
            if (vi < STABLE_VIEWERS) {
                checkPacketOrder(vi, v, violations);
            }
        }
    }

    private void checkPacketOrder(int viewerIndex, UUID viewer, List<String> violations) {
        Map<Integer, Boolean> present = new HashMap<>(); // entity id -> last lifecycle packet was a spawn
        Set<Integer> reportedEarly = new HashSet<>();
        for (FakePlatformBridge.PacketRecord record : bridge.flattenedPacketsFor(viewer)) {
            switch (record.kind()) {
                case "SPAWN_AS" -> present.put(record.entityId(), true);
                case "REMOVE" -> {
                    for (int id : (int[]) record.detail()) {
                        present.put(id, false);
                    }
                }
                case "REL_MOVE", "POS_SYNC", "META_AS" -> {
                    if (!present.containsKey(record.entityId()) && reportedEarly.add(record.entityId())) {
                        violations.add(record.kind() + " before first spawn of entity " + record.entityId()
                                + " for viewer " + viewerIndex);
                    }
                }
                default -> {
                }
            }
        }
        for (VirtualArmorStandEntity e : everCreated) {
            boolean lastIsSpawn = Boolean.TRUE.equals(present.get(e.entityId()));
            if (lastIsSpawn != e.isRenderedFor(viewer)) {
                violations.add("entity " + e.entityId() + " viewer " + viewerIndex + ": last lifecycle packet is "
                        + (lastIsSpawn ? "SPAWN" : "REMOVE/none") + " but rendered=" + e.isRenderedFor(viewer));
            }
        }
    }

    private void runScenario(long seed) throws Exception {
        for (int i = 0; i < POOL; i++) {
            pool.set(i, create(new Random(seed + i)));
        }
        Thread.UncaughtExceptionHandler handler = (t, e) -> problems.add("uncaught in " + t.getName() + ": " + e);
        LongAdder ops = new LongAdder();
        CountDownLatch start = new CountDownLatch(1);
        long endNanos = System.nanoTime() + RUN_MILLIS * 1_000_000L;
        List<Thread> threads = new ArrayList<>();
        for (int i = 0; i < THREADS; i++) {
            int index = i;
            Thread t = new Thread(() -> worker(index, seed, endNanos, ops, start), "budget-stress-" + i);
            t.setUncaughtExceptionHandler(handler);
            threads.add(t);
            t.start();
        }
        start.countDown();
        for (Thread t : threads) {
            t.join(RUN_MILLIS + 15_000L);
            assertTrue(!t.isAlive(), "worker did not finish (deadlock?): " + t.getName());
        }
        // Final quits happen while asynchronous budget work from the run may still be in flight.
        quit(STABLE_VIEWERS);
        quit(STABLE_VIEWERS + 1);
        quiesce();

        List<String> violations = new ArrayList<>(problems);
        int rendered = 0;
        int destroyed = 0;
        for (VirtualArmorStandEntity e : everCreated) {
            if (e.isDestroyed()) {
                destroyed++;
            }
            for (int vi = 0; vi < VIEWERS; vi++) {
                UUID v = viewers.get(vi);
                if (e.isRenderedFor(v)) {
                    rendered++;
                    if (e.isDestroyed()) {
                        violations.add("ghost: destroyed entity " + e.entityId() + " rendered for viewer " + vi);
                    }
                    if (!e.logicalViewers().contains(v)) {
                        violations.add("ghost: entity " + e.entityId() + " rendered for non-logical viewer " + vi);
                    }
                }
                if (!online[vi] && (e.isRenderedFor(v) || e.isDesiredFor(v) || e.logicalViewers().contains(v))) {
                    violations.add("quit viewer " + vi + " keeps state on entity " + e.entityId());
                }
            }
        }
        checkWantedState(violations);
        for (int vi = 0; vi < VIEWERS; vi++) {
            UUID v = viewers.get(vi);
            if (!online[vi] && hasPipeline(v)) {
                violations.add("quit viewer " + vi + " has a packet pipeline");
            }
            int unpinned = 0;
            Set<Integer> renderedIds = new HashSet<>();
            for (VirtualArmorStandEntity e : everCreated) {
                if (e.isRenderedFor(v)) {
                    renderedIds.add(e.entityId());
                    if (!e.isPinnedFor(v)) {
                        unpinned++;
                    }
                }
            }
            if (unpinned > VIEW_LIMIT) {
                violations.add("viewer " + vi + " has " + unpinned + " unpinned rendered entities, limit " + VIEW_LIMIT);
            }
            if (vi < STABLE_VIEWERS) {
                Set<Integer> client = clientView(v);
                Set<Integer> ghosts = new HashSet<>(client);
                ghosts.removeAll(renderedIds);
                Set<Integer> missing = new HashSet<>(renderedIds);
                missing.removeAll(client);
                if (!ghosts.isEmpty() || !missing.isEmpty()) {
                    violations.add("client view of viewer " + vi + " diverges: ghosts(on client, not rendered)="
                            + ghosts + " missing(rendered, not on client)=" + missing);
                }
            }
        }
        System.out.println("RenderBudgetStress seed=" + seed + " ops=" + ops.sum() + " entities=" + everCreated.size()
                + " destroyed=" + destroyed + " renderedPairs=" + rendered + " deliveries=" + bridge.deliveries().size()
                + " violations=" + violations.size());
        assertTrue(violations.isEmpty(), () -> violations.size() + " violations, first: "
                + violations.subList(0, Math.min(10, violations.size())));
    }
}
