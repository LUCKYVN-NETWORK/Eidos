package me.stella.eidos.platform.lifecycle;

import me.stella.eidos.api.ScopeId;
import me.stella.eidos.api.EidosScope;
import me.stella.eidos.api.ScopeId;
import me.stella.eidos.data.contract.ComponentKey;
import me.stella.eidos.data.contract.DataComponent;
import me.stella.eidos.data.contract.ThreadPolicy;
import me.stella.eidos.data.registry.ComponentRegistry;
import me.stella.eidos.execution.contract.EidosExecutor;
import me.stella.eidos.execution.contract.ExecutionMode;
import me.stella.eidos.execution.contract.TaskHandle;
import me.stella.eidos.execution.engine.ResilientExecutionEngine;
import me.stella.eidos.execution.engine.ScopedExecutor;
import me.stella.eidos.execution.flow.LaneFlow;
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

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.BooleanSupplier;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.*;

class PluginScopesTest {

    private record Mana() implements DataComponent {
        @Override
        public ComponentKey<?> key() {
            return null;
        }
    }

    private static final Logger LOG = Logger.getLogger("PluginScopesTest");
    private final UUID world = UUID.randomUUID();

    private FakeSyncDispatcher sync;
    private ResilientExecutionEngine engine;
    private FakePlatformBridge bridge;
    private PlayerSpatialIndex spatialIndex;
    private PacketFrameCoordinator frameCoordinator;
    private VirtualEntityManager entities;
    private ComponentRegistry components;
    private PluginScopes scopes;

    @BeforeEach
    void setUp() {
        sync = new FakeSyncDispatcher();
        engine = new ResilientExecutionEngine(LOG, sync, 4);
        bridge = new FakePlatformBridge();
        spatialIndex = new PlayerSpatialIndex(bridge, engine, LOG);
        frameCoordinator = new PacketFrameCoordinator(bridge, engine, spatialIndex, LOG);
        entities = new VirtualEntityManager(bridge, engine, spatialIndex, frameCoordinator, new ClientProtocolGate(),
                100, ExecutionMode.VIRTUAL);
        components = new ComponentRegistry();
        scopes = new PluginScopes(engine, entities, components, LOG, Duration.ofSeconds(2));
    }

    @AfterEach
    void tearDown() {
        scopes.closeAll();
        entities.despawnAll();
        frameCoordinator.clearAllPipelines();
        spatialIndex.shutdown();
        engine.close();
        sync.close();
    }

    private static ComponentKey<Mana> manaKey() {
        return ComponentKey.of("addon:mana", Mana.class, ThreadPolicy.values()[0]);
    }

    private VirtualArmorStandEntity stand(int x) {
        return entities.createArmorStand(ScopeId.RUNTIME, EntityPosition.of(world, x, 64, 0), ArmorStandState.DEFAULT);
    }

    @Test
    void sameScopeUntilClosedThenAFreshOne() {
        PluginScope first = scopes.scope("Addon");
        assertSame(first, scopes.scope("addon"), "names are case-insensitive");
        assertEquals(List.of("Addon"), scopes.owners());

        first.close();
        assertFalse(first.isOpen());
        assertTrue(scopes.owners().isEmpty());

        PluginScope second = scopes.scope("Addon");
        assertNotSame(first, second);
        assertTrue(second.isOpen());
    }

    @Test
    void reloadedOwnerCanRegisterTheSameComponentAgain() {
        PluginScope before = scopes.scope("Addon");
        before.register(manaKey());
        assertThrows(IllegalArgumentException.class, () -> components.register(manaKey(), ScopeId.RUNTIME),
                "the id is taken while the scope is open");

        before.close();
        assertTrue(components.findById("addon:mana").isEmpty());

        PluginScope after = scopes.scope("Addon");
        assertDoesNotThrow(() -> after.register(manaKey()));
        assertTrue(components.findById("addon:mana").isPresent());
    }

    @Test
    void closeRunsHooksLastFirstBeforeTasksAndEntitiesGo() throws Exception {
        PluginScope scope = scopes.scope("Addon");
        VirtualArmorStandEntity owned = scope.entities().adopt(stand(0));
        VirtualArmorStandEntity foreign = stand(1);
        List<String> order = new CopyOnWriteArrayList<>();
        AtomicBoolean executorUsableInHook = new AtomicBoolean();
        scope.onClose(() -> order.add("first"));
        scope.onClose(() -> {
            order.add("second");
            executorUsableInHook.set(!((ScopedExecutor) scope.executor()).isClosed());
            throw new IllegalStateException("a failing hook must not stop the others");
        });
        scope.onClose(() -> order.add("third"));

        scope.close();

        assertEquals(List.of("third", "second", "first"), order);
        assertTrue(executorUsableInHook.get(), "hooks run before the executor closes");
        assertTrue(owned.isDestroyed(), "owned entity destroyed");
        assertFalse(foreign.isDestroyed(), "other entities untouched");

        AtomicBoolean late = new AtomicBoolean();
        scope.onClose(() -> late.set(true));
        assertTrue(late.get(), "a hook added after close runs at once");
    }

    @Test
    void closeCancelsScheduledWorkWaitsForRunningAndRefusesNew() throws Exception {
        PluginScope scope = scopes.scope("Addon");
        EidosExecutor executor = scope.executor();
        AtomicInteger ticks = new AtomicInteger();
        TaskHandle<Void> periodic = executor.scheduleAtFixedRate(ExecutionMode.ASYNC,
                Duration.ofMillis(5), Duration.ofMillis(5), ticks::incrementAndGet);
        TaskHandle<Void> delayed = executor.schedule(ExecutionMode.ASYNC, Duration.ofSeconds(30), () -> fail("ran"));
        CountDownLatch running = new CountDownLatch(1);
        AtomicLong finished = new AtomicLong();
        executor.execute(ExecutionMode.VIRTUAL, () -> {
            running.countDown();
            sleepQuietly(300);
            finished.set(System.nanoTime());
        });
        assertTrue(running.await(2, TimeUnit.SECONDS));
        await(() -> ticks.get() > 0);

        scope.close();
        long closedAt = System.nanoTime();

        assertTrue(finished.get() != 0 && finished.get() <= closedAt, "close waited for the running task");
        assertTrue(periodic.status().isDone() && delayed.status().isDone(), "scheduled tasks settled");
        int ticksAtClose = ticks.get();
        Thread.sleep(50);
        assertEquals(ticksAtClose, ticks.get(), "periodic task stopped");

        ExecutionException refused = assertThrows(ExecutionException.class,
                () -> executor.submit(ExecutionMode.ASYNC, () -> 1).status().get(1, TimeUnit.SECONDS));
        assertInstanceOf(RejectedExecutionException.class, refused.getCause());
        assertThrows(RejectedExecutionException.class, () -> executor.execute(ExecutionMode.ASYNC, () -> fail("ran")));
        assertFalse(((ScopedExecutor) executor).tryExecute(ExecutionMode.ASYNC, () -> fail("ran")));
        assertFalse(engine.isClosed(), "the shared engine keeps running");
    }

    @Test
    void queuedTaskThatHasNotStartedDoesNotRunAfterClose() throws Exception {
        PluginScope scope = scopes.scope("Addon");
        AtomicBoolean ran = new AtomicBoolean();
        // Hold the fake main thread with unscoped work so the scope's SYNC tasks queue behind it.
        CountDownLatch release = new CountDownLatch(1);
        CountDownLatch held = new CountDownLatch(1);
        engine.execute(ExecutionMode.SYNC, () -> {
            held.countDown();
            try {
                release.await(5, TimeUnit.SECONDS);
            } catch (InterruptedException ignored) {
                Thread.currentThread().interrupt();
            }
        });
        assertTrue(held.await(2, TimeUnit.SECONDS));
        scope.executor().execute(ExecutionMode.SYNC, () -> ran.set(true));
        CompletableFuture<Integer> status = scope.executor().submit(ExecutionMode.SYNC, () -> 1).status();

        scope.close();
        release.countDown();
        engine.submit(ExecutionMode.SYNC, () -> null).status().get(2, TimeUnit.SECONDS);

        assertFalse(ran.get());
        ExecutionException failure = assertThrows(ExecutionException.class, () -> status.get(1, TimeUnit.SECONDS));
        assertInstanceOf(RejectedExecutionException.class, failure.getCause());
    }

    @Test
    void taskClosingItsOwnScopeDoesNotWaitForItself() throws Exception {
        PluginScope scope = scopes.scope("Addon");
        CompletableFuture<Long> took = new CompletableFuture<>();
        scope.executor().execute(ExecutionMode.ASYNC, () -> {
            long start = System.nanoTime();
            scope.close();
            took.complete((System.nanoTime() - start) / 1_000_000);
        });
        long millis = took.get(5, TimeUnit.SECONDS);
        assertTrue(millis < 1_000, "close from its own task took " + millis + " ms");
        assertFalse(scope.isOpen());
    }

    @Test
    void closedScopeRejectsRegistrationsAndUndoesThem() {
        PluginScope scope = scopes.scope("Addon");
        scope.close();
        VirtualArmorStandEntity late = stand(2);

        assertThrows(IllegalStateException.class, () -> scope.entities().adopt(late));
        assertFalse(late.isDestroyed(), "a foreign entity is not destroyed by a refused adoption");
        assertSame(ScopeId.RUNTIME, late.owner(), "a refused adoption leaves the previous owner");
        assertThrows(IllegalStateException.class,
                () -> scope.entities().createArmorStand(EntityPosition.of(world, 3, 64, 0), ArmorStandState.DEFAULT));
        assertEquals(1, entities.activeCount(), "a refused creation registers nothing");
        assertThrows(IllegalStateException.class, () -> scope.register(manaKey()));
        assertTrue(components.findById("addon:mana").isEmpty(), "a key registered after close is removed");
    }

    @Test
    void closeAllClosesEveryScopeAndStopsNewOnes() throws Exception {
        EidosScope a = scopes.scope("A");
        EidosScope b = scopes.scope("B");
        UUID viewer = UUID.randomUUID();
        spatialIndex.setSnapshot(Map.of(viewer, new PlayerSnapshot(viewer, world, 0, 64, 0, bridge.createHandle(viewer))));
        VirtualArmorStandEntity shown = a.entities().adopt(stand(3));
        shown.addViewer(viewer);
        await(() -> bridge.flattenedPacketsFor(viewer).stream().anyMatch(p -> p.kind().equals("SPAWN_AS")));
        bridge.clearDeliveries();
        // Hold the viewer's pipeline: at shutdown it is cleared right after, so removal must not queue there.
        CountDownLatch release = new CountDownLatch(1);
        frameCoordinator.pipelineFor(viewer).schedule(() -> {
            try {
                release.await(5, TimeUnit.SECONDS);
            } catch (InterruptedException ignored) {
                Thread.currentThread().interrupt();
            }
        });

        AtomicBoolean removedBeforeRelease = new AtomicBoolean();
        try {
            scopes.closeAll();
            removedBeforeRelease.set(bridge.flattenedPacketsFor(viewer).stream().anyMatch(p -> p.kind().equals("REMOVE")));
        } finally {
            release.countDown();
        }

        assertFalse(a.isOpen());
        assertFalse(b.isOpen());
        assertThrows(IllegalStateException.class, () -> scopes.scope("C"));
        assertTrue(removedBeforeRelease.get(), "removal sent before closeAll returned, without waiting on a pipeline");
    }

    @Test
    void scopedExecutorRunsAndRefusesLaneFlowsAcrossClose() throws Exception {
        PluginScope scope = scopes.scope("FlowAddon");
        EidosExecutor exec = scope.executor();

        LaneFlow<String, String> multiHop = LaneFlow.<String>input()
                .thenApply(ExecutionMode.VIRTUAL, s -> s + "-v")
                .thenApply(ExecutionMode.SYNC, s -> s + "-" + exec.isMainThread());
        assertEquals("hi-v-true", exec.start(multiHop, "hi").status().get(3, TimeUnit.SECONDS));

        CompletableFuture<String> source = CompletableFuture.completedFuture("async");
        assertEquals("async-v-true", exec.startAfter(multiHop, source).status().get(3, TimeUnit.SECONDS));

        scope.close();

        // Even an empty input() flow must be rejected when the scope is closed.
        ExecutionException startErr = assertThrows(ExecutionException.class,
                () -> exec.start(LaneFlow.<String>input(), "x").status().get(1, TimeUnit.SECONDS));
        assertInstanceOf(RejectedExecutionException.class, startErr.getCause());

        ExecutionException afterErr = assertThrows(ExecutionException.class,
                () -> exec.startAfter(multiHop, CompletableFuture.completedFuture("x")).status().get(1, TimeUnit.SECONDS));
        assertInstanceOf(RejectedExecutionException.class, afterErr.getCause());

        AtomicBoolean failed = new AtomicBoolean();
        exec.fire(multiHop, "x", err -> failed.set(err instanceof RejectedExecutionException));
        assertTrue(failed.get(), "fire(flow, input, onFailure) reports rejection when closed");
    }

    @Test
    void scopeCreationRacingPluginDisableLeavesNoOpenScope() throws Exception {
        java.util.concurrent.ExecutorService pool = java.util.concurrent.Executors.newFixedThreadPool(9);
        try {
            for (int iteration = 0; iteration < 50; iteration++) {
                String name = "RacePlugin" + iteration;
                org.bukkit.plugin.Plugin plugin = (org.bukkit.plugin.Plugin) java.lang.reflect.Proxy.newProxyInstance(
                        org.bukkit.plugin.Plugin.class.getClassLoader(),
                        new Class<?>[]{org.bukkit.plugin.Plugin.class},
                        (proxy, method, args) -> switch (method.getName()) {
                            case "getName" -> name;
                            case "hashCode" -> name.hashCode();
                            case "equals" -> args[0] instanceof org.bukkit.plugin.Plugin o && name.equals(o.getName());
                            case "toString" -> name;
                            default -> throw new UnsupportedOperationException(method.getName());
                        });
                CountDownLatch start = new CountDownLatch(1);
                java.util.List<java.util.concurrent.Future<?>> work = new java.util.ArrayList<>();
                for (int t = 0; t < 8; t++) {
                    work.add(pool.submit(() -> {
                        start.await();
                        for (int i = 0; i < 200; i++) {
                            try {
                                scopes.scope(plugin);
                            } catch (IllegalStateException disabled) {
                                return null;
                            }
                        }
                        return null;
                    }));
                }
                work.add(pool.submit(() -> {
                    start.await();
                    scopes.pluginDisabled(plugin);
                    return null;
                }));
                start.countDown();
                for (java.util.concurrent.Future<?> f : work) {
                    f.get(30, TimeUnit.SECONDS);
                }
                assertFalse(scopes.owners().contains(name),
                        "iteration " + iteration + ": disabled plugin cannot leave open scope");
                assertThrows(IllegalStateException.class, () -> scopes.scope(plugin));
            }
        } finally {
            pool.shutdownNow();
        }
    }

    private static void sleepQuietly(long millis) {
        long until = System.nanoTime() + millis * 1_000_000L;
        while (System.nanoTime() < until) {
            try {
                Thread.sleep(Math.max(1, (until - System.nanoTime()) / 1_000_000L));
            } catch (InterruptedException ignored) {
                // keep running: close() must wait for the task, not interrupt it
            }
        }
    }

    private static void await(BooleanSupplier condition) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(3);
        while (!condition.getAsBoolean()) {
            if (System.nanoTime() > deadline) {
                fail("condition not met in time");
            }
            Thread.sleep(5);
        }
    }
}
