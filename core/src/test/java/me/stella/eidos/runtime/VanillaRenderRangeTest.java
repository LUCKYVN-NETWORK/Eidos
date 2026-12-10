package me.stella.eidos.runtime;

import me.stella.eidos.api.ScopeId;
import me.stella.eidos.execution.contract.ExecutionMode;
import me.stella.eidos.execution.engine.ResilientExecutionEngine;
import me.stella.eidos.platform.bridge.ClientProtocolGate;
import me.stella.eidos.platform.network.PacketFrameCoordinator;
import me.stella.eidos.platform.spatial.PlayerSnapshot;
import me.stella.eidos.platform.spatial.PlayerSpatialIndex;
import me.stella.eidos.runtime.entity.AbstractVirtualEntity;
import me.stella.eidos.runtime.entity.VirtualDisplayEntity;
import me.stella.eidos.runtime.model.TextAppearance;
import me.stella.eidos.runtime.entity.VirtualEntityType;
import me.stella.eidos.runtime.model.ArmorStandState;
import me.stella.eidos.runtime.model.DisplayAppearance;
import me.stella.eidos.runtime.model.EntityPosition;
import me.stella.eidos.runtime.model.Transform;
import me.stella.eidos.runtime.tracking.VirtualEntityManager;
import me.stella.eidos.testsupport.FakePlatformBridge;
import me.stella.eidos.testsupport.FakeSyncDispatcher;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.inventory.ItemStack;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import java.util.function.BooleanSupplier;
import java.util.logging.Level;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

/** Vanilla render range: per-type tracking range from spigot.yml, limited by the viewer's send view distance. */
class VanillaRenderRangeTest {

    private static final long AWAIT_MILLIS = 5_000L;

    private FakeSyncDispatcher sync;
    private ResilientExecutionEngine engine;
    private FakePlatformBridge bridge;
    private PlayerSpatialIndex spatialIndex;
    private PacketFrameCoordinator frameCoordinator;
    private VirtualEntityManager manager;
    private final UUID world = UUID.randomUUID();
    private final Map<UUID, PlayerSnapshot> snapshot = new HashMap<>();

    @BeforeEach
    void setUp() {
        Logger log = Logger.getLogger("VanillaRenderRangeTest");
        log.setLevel(Level.OFF);
        sync = new FakeSyncDispatcher();
        engine = new ResilientExecutionEngine(log, sync, 4);
        bridge = new FakePlatformBridge();
        spatialIndex = new PlayerSpatialIndex(bridge, engine, log);
        frameCoordinator = new PacketFrameCoordinator(bridge, engine, spatialIndex, log);
        manager = new VirtualEntityManager(bridge, engine, spatialIndex, frameCoordinator, new ClientProtocolGate(),
                50, ExecutionMode.VIRTUAL);
        manager.useVanillaRenderRange();
    }

    @AfterEach
    void tearDown() {
        manager.despawnAll();
        frameCoordinator.clearAllPipelines();
        spatialIndex.shutdown();
        engine.close();
        sync.close();
    }

    private UUID viewer(int sendViewDistance) {
        UUID v = UUID.randomUUID();
        snapshot.put(v, new PlayerSnapshot(v, world, 0, 64, 0, bridge.createHandle(v), sendViewDistance));
        spatialIndex.setSnapshot(new HashMap<>(snapshot));
        return v;
    }

    private AbstractVirtualEntity stand(double x) {
        return manager.createArmorStand(ScopeId.RUNTIME, EntityPosition.of(world, x, 64, 0), ArmorStandState.DEFAULT);
    }

    private AbstractVirtualEntity display(double x) {
        return manager.createDisplay(ScopeId.RUNTIME, EntityPosition.of(world, x, 64, 0),
                VirtualDisplayEntity.Content.text(TextAppearance.of(net.kyori.adventure.text.Component.text("t"))),
                Transform.IDENTITY, DisplayAppearance.DEFAULT);
    }

    private AbstractVirtualEntity item(double x) {
        return manager.createItem(ScopeId.RUNTIME, EntityPosition.of(world, x, 64, 0), new ItemStack() {
            @Override
            public ItemStack clone() {
                return this;
            }
        }, false);
    }

    private static void sleep(long ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            fail("interrupted");
        }
    }

    private static void await(String what, BooleanSupplier condition) {
        long deadline = System.nanoTime() + AWAIT_MILLIS * 1_000_000L;
        while (System.nanoTime() < deadline) {
            if (condition.getAsBoolean()) {
                return;
            }
            sleep(5);
        }
        fail("timed out waiting for: " + what);
    }

    private static void holds(String what, long millis, BooleanSupplier condition) {
        long deadline = System.nanoTime() + millis * 1_000_000L;
        while (System.nanoTime() < deadline) {
            if (!condition.getAsBoolean()) {
                fail("stopped holding: " + what);
            }
            sleep(5);
        }
    }

    @Test
    void eachTypeUsesItsOwnVanillaRange() {
        UUID v = viewer(32);
        AbstractVirtualEntity standIn = stand(60);
        AbstractVirtualEntity standOut = stand(70);
        AbstractVirtualEntity itemIn = item(90);
        AbstractVirtualEntity itemOut = item(100);
        AbstractVirtualEntity displayIn = display(120);
        AbstractVirtualEntity displayOut = display(130);
        for (AbstractVirtualEntity e : new AbstractVirtualEntity[]{standIn, standOut, itemIn, itemOut, displayIn, displayOut}) {
            e.addViewer(v);
        }

        await("in-range entities rendered", () ->
                standIn.isRenderedFor(v) && itemIn.isRenderedFor(v) && displayIn.isRenderedFor(v));
        holds("out-of-range entities stay hidden", 300, () ->
                !standOut.isRenderedFor(v) && !itemOut.isRenderedFor(v) && !displayOut.isRenderedFor(v));
    }

    @Test
    void rangesComeFromTheLoadedSpigotConfiguration() {
        YamlConfiguration spigot = new YamlConfiguration();
        try {
            spigot.loadFromString("world-settings:\n  default:\n    entity-tracking-range:\n      other: 20\n");
        } catch (Exception e) {
            throw new AssertionError(e);
        }
        manager.trackingRanges().load(spigot);
        UUID v = viewer(32);
        AbstractVirtualEntity near = stand(15);
        AbstractVirtualEntity far = stand(25);
        near.addViewer(v);
        far.addViewer(v);

        await("armor stand inside the configured 20 blocks", () -> near.isRenderedFor(v));
        holds("armor stand beyond it", 300, () -> !far.isRenderedFor(v));
    }

    @Test
    void theViewersSendViewDistanceLimitsTheRange() {
        UUID small = viewer(4);   // 64 blocks
        UUID large = viewer(16);  // 256 blocks
        AbstractVirtualEntity wide = display(100); // display range 128
        wide.addViewer(small);
        wide.addViewer(large);

        await("rendered for the viewer with the larger send distance", () -> wide.isRenderedFor(large));
        holds("not rendered for the viewer with a 64 block send distance", 300, () -> !wide.isRenderedFor(small));
    }

    @Test
    void aViewerWithUnknownSendViewDistanceUsesTheTypeRangeAlone() {
        UUID v = viewer(0);
        AbstractVirtualEntity wide = display(120);
        wide.addViewer(v);
        await("rendered by the type range", () -> wide.isRenderedFor(v));
    }

    @Test
    void anEntityRangeReplacesTheTypeRangeButStaysLimitedBySendDistance() {
        UUID v = viewer(8); // 128 blocks
        AbstractVirtualEntity longer = stand(100);
        longer.setRenderRange(200); // beyond the 64 block type range, within the send distance
        AbstractVirtualEntity capped = stand(150);
        capped.setRenderRange(500); // beyond the send distance
        AbstractVirtualEntity shorter = display(50);
        shorter.setRenderRange(30);
        longer.addViewer(v);
        capped.addViewer(v);
        shorter.addViewer(v);

        await("override longer than the type range renders", () -> longer.isRenderedFor(v));
        holds("override beyond the send distance does not", 300, () -> !capped.isRenderedFor(v));
        assertFalse(shorter.isRenderedFor(v), "override shorter than the type range hides");
    }

    @Test
    void anInfiniteEntityRangeIsUnlimited() {
        UUID v = viewer(4);
        AbstractVirtualEntity forever = stand(5_000);
        forever.setRenderRange(Double.POSITIVE_INFINITY);
        forever.addViewer(v);
        await("rendered far beyond every range", () -> forever.isRenderedFor(v));
    }

    @Test
    void anExplicitGlobalRangeIsNotLimitedBySendDistanceNorByType() {
        manager.setRenderRange(200);
        assertTrue(Double.compare(200.0, manager.renderRange()) == 0);
        assertFalse(manager.isVanillaRenderRange());
        UUID v = viewer(2); // 32 blocks
        AbstractVirtualEntity stand = stand(150); // type range would be 64
        stand.addViewer(v);
        await("rendered at the configured 200 blocks", () -> stand.isRenderedFor(v));

        manager.useVanillaRenderRange();
        await("removed again under the vanilla range", () -> !stand.isRenderedFor(v));
    }

    @Test
    void theSendDistanceCapAppliesPerWorldRange() {
        YamlConfiguration spigot = new YamlConfiguration();
        try {
            spigot.loadFromString("world-settings:\n  default:\n    entity-tracking-range:\n      other: 64\n"
                    + "  arena:\n    entity-tracking-range:\n      other: 200\n");
        } catch (Exception e) {
            throw new AssertionError(e);
        }
        manager.trackingRanges().load(spigot);
        manager.trackingRanges().loadWorld(world, "arena", spigot);
        UUID v = viewer(16); // 256 blocks
        AbstractVirtualEntity stand = stand(150);
        stand.addViewer(v);
        await("the world's 200 block range applies", () -> stand.isRenderedFor(v));
    }
}
