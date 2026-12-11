package me.stella.eidos.platform.lifecycle;

import me.stella.eidos.api.ScopeEntities;
import me.stella.eidos.api.ScopeId;
import me.stella.eidos.data.contract.ComponentKey;
import me.stella.eidos.data.contract.DataComponent;
import me.stella.eidos.data.contract.ThreadPolicy;
import me.stella.eidos.data.registry.ComponentRegistry;
import me.stella.eidos.execution.contract.ExecutionMode;
import me.stella.eidos.execution.engine.ResilientExecutionEngine;
import me.stella.eidos.platform.bridge.ClientProtocolGate;
import me.stella.eidos.platform.network.PacketFrameCoordinator;
import me.stella.eidos.platform.spatial.PlayerSpatialIndex;
import me.stella.eidos.runtime.entity.VirtualArmorStandEntity;
import me.stella.eidos.runtime.entity.VirtualDisplayEntity;
import me.stella.eidos.runtime.entity.VirtualEntityType;
import me.stella.eidos.runtime.entity.VirtualItemEntity;
import me.stella.eidos.runtime.model.ArmorStandState;
import me.stella.eidos.runtime.model.EntityPosition;
import me.stella.eidos.runtime.model.TextAppearance;
import me.stella.eidos.testsupport.FakePlatformBridge;
import me.stella.eidos.testsupport.FakeSyncDispatcher;
import me.stella.eidos.runtime.tracking.VirtualEntityManager;
import net.kyori.adventure.text.Component;
import org.bukkit.Material;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.Plugin;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Proxy;
import java.time.Duration;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.*;

/** Ownership of entities and components through a scope: creation, adoption, close, and re-creation. */
class ScopeOwnershipTest {

    private record Mana() implements DataComponent {
        @Override
        public ComponentKey<?> key() {
            return null;
        }
    }

    private static final Logger LOG = Logger.getLogger("ScopeOwnershipTest");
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

    private EntityPosition at(int x) {
        return EntityPosition.of(world, x, 64, 0);
    }

    private static ItemStack item() {
        return new ItemStack() {
            @Override
            public ItemStack clone() {
                return this;
            }
        };
    }

    private static ComponentKey<Mana> manaKey() {
        return ComponentKey.of("addon:mana", Mana.class, ThreadPolicy.values()[0]);
    }

    private static Plugin plugin(String name) {
        return (Plugin) Proxy.newProxyInstance(Plugin.class.getClassLoader(), new Class<?>[]{Plugin.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "getName" -> name;
                    // Like Bukkit's PluginBase: equal by name, so a reloaded instance equals the old one.
                    case "hashCode" -> name.hashCode();
                    case "equals" -> args[0] instanceof Plugin other && name.equals(other.getName());
                    case "toString" -> "Plugin[" + name + "]";
                    default -> throw new UnsupportedOperationException(method.getName());
                });
    }

    private PluginScope open(String name) {
        return scopes.scope(name);
    }

    @Test
    void scopeCreatedEntitiesAreOwnedFromCreationAndDestroyedByClose() {
        PluginScope scope = open("Addon");
        ScopeEntities create = scope.entities();

        VirtualArmorStandEntity stand = create.createArmorStand(at(0));
        VirtualDisplayEntity text = create.createTextDisplay(at(1), Component.text("hi"));
        VirtualDisplayEntity block = create.createBlockDisplay(at(2), Material.STONE);
        VirtualDisplayEntity itemDisplay = create.createItemDisplay(at(3), item());
        VirtualItemEntity dropped = create.createItem(at(4), item());

        for (var entity : java.util.List.of(stand, text, block, itemDisplay, dropped)) {
            assertSame(scope.id(), entity.owner(), "owned from the moment it exists");
        }
        assertEquals(VirtualEntityType.TEXT_DISPLAY, text.type());
        assertEquals(VirtualEntityType.BLOCK_DISPLAY, block.type());
        assertEquals(VirtualEntityType.ITEM_DISPLAY, itemDisplay.type());
        assertNotNull(text.textAppearance(), "content is set before the first spawn");
        assertEquals(5, create.count());
        assertEquals(5, entities.activeCount());

        VirtualArmorStandEntity other = open("Other").entities().createArmorStand(at(5), ArmorStandState.DEFAULT);
        scope.close();

        assertEquals(0, create.count());
        for (var entity : java.util.List.of(stand, text, block, itemDisplay, dropped)) {
            assertTrue(entity.isDestroyed());
        }
        assertFalse(other.isDestroyed(), "another scope's entity is untouched");
        assertEquals(1, entities.activeCount());
    }

    @Test
    void creationRejectsNullContentInsteadOfSubstitutingDefaults() {
        ScopeEntities create = open("Addon").entities();
        assertThrows(NullPointerException.class, () -> create.createArmorStand(at(0), null));
        assertThrows(NullPointerException.class, () -> create.createTextDisplay(at(0), (TextAppearance) null));
        assertThrows(NullPointerException.class, () -> create.createTextDisplay(at(0), (Component) null));
        assertThrows(NullPointerException.class, () -> create.createBlockDisplay(at(0), null, null));
        assertThrows(NullPointerException.class, () -> create.createItemDisplay(at(0), null));
        assertThrows(NullPointerException.class, () -> create.createItem(at(0), null));
        assertEquals(0, entities.activeCount(), "a rejected creation registers nothing");
    }

    @Test
    void creationAfterScopeCloseThrowsAndRegistersNothing() {
        PluginScope scope = open("Addon");
        scope.close();
        assertThrows(IllegalStateException.class,
                () -> scope.entities().createArmorStand(at(0), ArmorStandState.DEFAULT));
        assertThrows(IllegalStateException.class,
                () -> scope.entities().createTextDisplay(at(0), TextAppearance.of(Component.text("x"))));
        assertThrows(IllegalStateException.class, () -> scope.entities().createItem(at(0), item()));
        assertEquals(0, entities.activeCount());
        assertEquals(0, scope.entities().count());
    }

    @Test
    void creationAfterRuntimeShutdownThrowsAndRegistersNothing() {
        PluginScope scope = open("Addon");
        entities.despawnAll();
        assertThrows(IllegalStateException.class,
                () -> scope.entities().createArmorStand(at(0), ArmorStandState.DEFAULT));
        assertThrows(IllegalStateException.class,
                () -> entities.createArmorStand(ScopeId.RUNTIME, at(0), ArmorStandState.DEFAULT));
        assertEquals(0, entities.activeCount());
    }

    @Test
    void adoptTransfersAnEntityEidosCreatedAndCloseDestroysIt() {
        PluginScope scope = open("Addon");
        VirtualArmorStandEntity runtimeOwned =
                entities.createArmorStand(ScopeId.RUNTIME, at(0), ArmorStandState.DEFAULT);

        assertSame(runtimeOwned, scope.entities().adopt(runtimeOwned));
        assertSame(scope.id(), runtimeOwned.owner());
        assertEquals(1, scope.entities().count());
        assertSame(runtimeOwned, scope.entities().adopt(runtimeOwned), "adopting an own entity is a no-op");

        scope.close();
        assertTrue(runtimeOwned.isDestroyed());
    }

    @Test
    void adoptRejectsAnotherScopesEntityAndDestroyedEntities() {
        PluginScope a = open("A");
        PluginScope b = open("B");
        VirtualArmorStandEntity ofA = a.entities().createArmorStand(at(0), ArmorStandState.DEFAULT);
        assertThrows(IllegalArgumentException.class, () -> b.entities().adopt(ofA));
        assertSame(a.id(), ofA.owner());
        assertFalse(ofA.isDestroyed());

        VirtualArmorStandEntity dead = entities.createArmorStand(ScopeId.RUNTIME, at(1), ArmorStandState.DEFAULT);
        dead.destroy();
        assertThrows(IllegalStateException.class, () -> b.entities().adopt(dead));
        assertSame(ScopeId.RUNTIME, dead.owner());
    }

    @Test
    void adoptOnAClosedScopeLeavesTheEntityWithItsOwnerAlive() {
        PluginScope scope = open("Addon");
        scope.close();
        VirtualArmorStandEntity entity = entities.createArmorStand(ScopeId.RUNTIME, at(0), ArmorStandState.DEFAULT);
        assertThrows(IllegalStateException.class, () -> scope.entities().adopt(entity));
        assertSame(ScopeId.RUNTIME, entity.owner());
        assertFalse(entity.isDestroyed());
    }

    @Test
    void transferMovesOwnershipSoOnlyTheTargetCloseDestroysTheEntity() {
        PluginScope giver = open("Giver");
        PluginScope taker = open("Taker");
        VirtualArmorStandEntity stand = giver.entities().createArmorStand(at(0), ArmorStandState.DEFAULT);

        assertSame(stand, giver.entities().transfer(stand, taker));
        assertSame(taker.id(), stand.owner());
        assertEquals(0, giver.entities().count());
        assertEquals(1, taker.entities().count());

        giver.close();
        assertFalse(stand.isDestroyed(), "closing the previous owner leaves a transferred entity alone");
        taker.close();
        assertTrue(stand.isDestroyed());
        assertEquals(0, entities.activeCount());
    }

    @Test
    void destroyAllClearsOnlyThisScopesEntitiesAndKeepsItOpen() {
        PluginScope mine = open("Mine");
        PluginScope theirs = open("Theirs");
        VirtualArmorStandEntity a = mine.entities().createArmorStand(at(0), ArmorStandState.DEFAULT);
        VirtualArmorStandEntity b = mine.entities().createArmorStand(at(1), ArmorStandState.DEFAULT);
        VirtualArmorStandEntity other = theirs.entities().createArmorStand(at(2), ArmorStandState.DEFAULT);

        assertEquals(2, mine.entities().destroyAll());

        assertTrue(a.isDestroyed());
        assertTrue(b.isDestroyed());
        assertFalse(other.isDestroyed());
        assertTrue(mine.isOpen());
        assertEquals(0, mine.entities().count());
        assertFalse(mine.entities().createArmorStand(at(3), ArmorStandState.DEFAULT).isDestroyed(),
                "the scope keeps creating after destroyAll");
    }

    @Test
    void transferRejectsEntitiesTheScopeDoesNotOwnAndClosedTargets() {
        PluginScope giver = open("Giver");
        PluginScope taker = open("Taker");
        VirtualArmorStandEntity foreign = taker.entities().createArmorStand(at(0), ArmorStandState.DEFAULT);
        assertThrows(IllegalArgumentException.class, () -> giver.entities().transfer(foreign, taker));

        VirtualArmorStandEntity stand = giver.entities().createArmorStand(at(1), ArmorStandState.DEFAULT);
        taker.close();
        assertThrows(IllegalStateException.class, () -> giver.entities().transfer(stand, taker));
        assertSame(giver.id(), stand.owner(), "a refused transfer leaves the entity with its owner");
        assertFalse(stand.isDestroyed());

        stand.destroy();
        PluginScope other = open("Other");
        assertThrows(IllegalStateException.class, () -> giver.entities().transfer(stand, other));
    }

    @Test
    void transferDestroysEntityWhenBothTargetAndSourceCloseMidTransfer() {
        PluginScope giver = open("Giver");
        PluginScope taker = open("Taker");
        VirtualArmorStandEntity stand = giver.entities().createArmorStand(at(0), ArmorStandState.DEFAULT);
        giver.transferHook = () -> {
            taker.close();
            giver.close();
        };

        assertThrows(IllegalStateException.class, () -> giver.entities().transfer(stand, taker));
        assertTrue(stand.isDestroyed(), "entity must not survive when both scopes close mid-transfer");
        assertEquals(0, entities.activeCount());
    }

    @Test
    void closedScopeRegisterThrowsIllegalStateBeforeDuplicateCheckAndNullCreationThrowsNpe() {
        PluginScope active = open("Active");
        active.register(manaKey());

        PluginScope closed = open("Closed");
        closed.close();
        assertThrows(IllegalStateException.class, () -> closed.register(manaKey()));
        assertTrue(components.findById("addon:mana").isPresent(), "other scope's registration stays intact");

        assertThrows(NullPointerException.class, () -> closed.entities().createArmorStand(null, ArmorStandState.DEFAULT));
        assertThrows(NullPointerException.class, () -> closed.entities().createArmorStand(at(0), null));
        assertThrows(NullPointerException.class, () -> closed.entities().createTextDisplay(null, TextAppearance.of(Component.text("x"))));
        assertThrows(NullPointerException.class, () -> closed.entities().createBlockDisplay(null, Material.STONE, null));
        assertThrows(NullPointerException.class, () -> closed.entities().createItemDisplay(null, item()));
        assertThrows(NullPointerException.class, () -> closed.entities().createItem(null, item()));
        assertThrows(NullPointerException.class, () -> entities.setGlobalViewerBlacklisted(null, true));
        assertFalse(entities.isGlobalViewerBlacklisted(null));
    }

    @Test
    void secondConcurrentCloseWaitsForTheFirst() throws Exception {
        PluginScope scope = open("Addon");
        CountDownLatch inHook = new CountDownLatch(1);
        CountDownLatch finishHook = new CountDownLatch(1);
        AtomicBoolean hookDone = new AtomicBoolean();
        scope.onClose(() -> {
            inHook.countDown();
            try {
                finishHook.await(5, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            hookDone.set(true);
        });
        CompletableFuture<Void> first = CompletableFuture.runAsync(scope::close);
        assertTrue(inHook.await(2, TimeUnit.SECONDS));

        AtomicBoolean secondReturned = new AtomicBoolean();
        AtomicBoolean hookDoneWhenSecondReturned = new AtomicBoolean();
        CompletableFuture<Void> second = CompletableFuture.runAsync(() -> {
            scope.close();
            hookDoneWhenSecondReturned.set(hookDone.get());
            secondReturned.set(true);
        });
        Thread.sleep(150);
        assertFalse(secondReturned.get(), "the second close waits while the first is still running hooks");

        finishHook.countDown();
        first.get(5, TimeUnit.SECONDS);
        second.get(5, TimeUnit.SECONDS);
        assertTrue(hookDoneWhenSecondReturned.get());
        assertFalse(scope.isOpen());
    }

    @Test
    void secondConcurrentCloseNeverWaitsForever() throws Exception {
        scopes = new PluginScopes(engine, entities, components, LOG, Duration.ofMillis(100));
        PluginScope scope = open("Addon");
        CountDownLatch inHook = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        scope.onClose(() -> {
            inHook.countDown();
            try {
                release.await(30, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        });
        CompletableFuture<Void> first = CompletableFuture.runAsync(scope::close);
        assertTrue(inHook.await(2, TimeUnit.SECONDS));
        long start = System.nanoTime();
        CompletableFuture.runAsync(scope::close).get(10, TimeUnit.SECONDS);
        long millis = (System.nanoTime() - start) / 1_000_000;
        assertTrue(millis < 5_000, "bounded wait took " + millis + " ms");
        release.countDown();
        first.get(5, TimeUnit.SECONDS);
    }

    @Test
    void closeFromInsideAHookReturnsWithoutDeadlock() throws Exception {
        PluginScope scope = open("Addon");
        AtomicBoolean returned = new AtomicBoolean();
        scope.onClose(() -> {
            scope.close();
            returned.set(true);
        });
        CompletableFuture.runAsync(scope::close).get(5, TimeUnit.SECONDS);
        assertTrue(returned.get());
        assertFalse(scope.isOpen());
    }

    @Test
    void scopeOfPluginAfterItsDisableThrowsForTheSameInstanceOnly() {
        Plugin addon = plugin("Addon");
        PluginScope first = scopes.scope(addon);
        scopes.pluginDisabled(addon);
        assertFalse(first.isOpen());

        IllegalStateException refused = assertThrows(IllegalStateException.class, () -> scopes.scope(addon));
        assertTrue(refused.getMessage().contains("onClose"), refused.getMessage());

        Plugin reloaded = plugin("Addon");
        PluginScope fresh = scopes.scope(reloaded);
        assertTrue(fresh.isOpen());
        assertNotSame(first, fresh);
        assertNotSame(first.id(), fresh.id());
        assertTrue(fresh.id().generation() > first.id().generation());
    }

    @Test
    void manualCloseOfAnEnabledPluginsScopeGivesAFreshScope() {
        Plugin addon = plugin("Addon");
        PluginScope first = scopes.scope(addon);
        first.close();
        PluginScope second = scopes.scope(addon);
        assertTrue(second.isOpen());
        assertNotSame(first, second);
    }

    @Test
    void sameComponentIdsRegisterAgainAfterClose() {
        PluginScope before = open("Addon");
        before.register(manaKey());
        before.close();
        assertTrue(components.findById("addon:mana").isEmpty());

        PluginScope after = open("Addon");
        assertDoesNotThrow(() -> after.register(manaKey()));
        assertTrue(components.findById("addon:mana").isPresent());
    }

    @Test
    void newScopeWaitsForAClosingPredecessorBeforeRegisteringTheSameIds() throws Exception {
        PluginScope before = open("Addon");
        before.register(manaKey());
        CountDownLatch inHook = new CountDownLatch(1);
        before.onClose(() -> {
            inHook.countDown();
            try {
                Thread.sleep(300);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        });
        CompletableFuture<Void> closing = CompletableFuture.runAsync(before::close);
        assertTrue(inHook.await(2, TimeUnit.SECONDS));
        assertTrue(components.findById("addon:mana").isPresent(), "still registered while closing");

        PluginScope created = scopes.scope("Addon");
        assertFalse(before.isOpen());
        assertNotSame(before, created);
        assertDoesNotThrow(() -> created.register(manaKey()), "the predecessor finished before the new scope existed");
        closing.get(5, TimeUnit.SECONDS);
        assertTrue(components.findById("addon:mana").isPresent());
    }
}
