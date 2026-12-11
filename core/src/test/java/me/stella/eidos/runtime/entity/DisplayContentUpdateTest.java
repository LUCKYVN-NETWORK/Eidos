package me.stella.eidos.runtime.entity;

import me.stella.eidos.api.ScopeId;
import me.stella.eidos.execution.contract.ExecutionMode;
import me.stella.eidos.execution.engine.ResilientExecutionEngine;
import me.stella.eidos.platform.bridge.ClientProtocolGate;
import me.stella.eidos.platform.network.PacketFrameCoordinator;
import me.stella.eidos.platform.spatial.PlayerSpatialIndex;
import me.stella.eidos.runtime.model.DisplayAppearance;
import me.stella.eidos.runtime.model.EntityPosition;
import me.stella.eidos.runtime.model.TextAppearance;
import me.stella.eidos.runtime.model.Transform;
import me.stella.eidos.runtime.tracking.VirtualEntityManager;
import me.stella.eidos.testsupport.FakePlatformBridge;
import me.stella.eidos.testsupport.FakePlatformBridge.PacketRecord;
import me.stella.eidos.testsupport.FakeSyncDispatcher;
import net.kyori.adventure.text.Component;
import org.bukkit.Material;
import org.bukkit.entity.ItemDisplay;
import org.bukkit.inventory.ItemStack;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.UUID;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * A block, item or teleport-duration change made after spawn must reach viewers that already render the
 * entity: exactly one packet per change, nothing for a repeated value, and the current content on a resync.
 */
class DisplayContentUpdateTest {

    /** Offline stand-in: a real ItemStack needs a booted server registry. */
    private static final class StubItem extends ItemStack {
        @Override
        public ItemStack clone() {
            return this;
        }

        @Override
        public boolean equals(Object other) {
            return this == other;
        }

        @Override
        public int hashCode() {
            return System.identityHashCode(this);
        }
    }

    private FakeSyncDispatcher sync;
    private ResilientExecutionEngine engine;
    private FakePlatformBridge bridge;
    private PlayerSpatialIndex spatialIndex;
    private PacketFrameCoordinator frames;
    private VirtualEntityManager manager;
    private final UUID world = UUID.randomUUID();

    @BeforeEach
    void setUp() {
        Logger log = Logger.getLogger("DisplayContentUpdateTest");
        sync = new FakeSyncDispatcher();
        engine = new ResilientExecutionEngine(log, sync, 2);
        bridge = new FakePlatformBridge();
        spatialIndex = new PlayerSpatialIndex(bridge, engine, log);
        frames = new PacketFrameCoordinator(bridge, engine, spatialIndex, log);
        manager = new VirtualEntityManager(bridge, engine, spatialIndex, frames, new ClientProtocolGate(),
                100, ExecutionMode.VIRTUAL);
    }

    @AfterEach
    void tearDown() {
        manager.despawnAll();
        frames.clearAllPipelines();
        spatialIndex.shutdown();
        engine.close();
        sync.close();
    }

    /** A display created with placeholder content; each test then changes it after spawn. */
    private VirtualDisplayEntity display(VirtualEntityType type) {
        VirtualDisplayEntity.Content content = switch (type) {
            case TEXT_DISPLAY -> VirtualDisplayEntity.Content.text(TextAppearance.of(Component.text("")));
            case BLOCK_DISPLAY -> VirtualDisplayEntity.Content.block(Material.DIRT, null);
            case ITEM_DISPLAY -> VirtualDisplayEntity.Content.item(new StubItem(), ItemDisplay.ItemDisplayTransform.FIXED);
            default -> throw new IllegalArgumentException("not a display type: " + type);
        };
        return new VirtualDisplayEntity(manager, ScopeId.RUNTIME, 777_002, content,
                EntityPosition.of(world, 0, 64, 0), Transform.builder().build(), DisplayAppearance.DEFAULT);
    }

    private static List<PacketRecord> ofKind(List<Object> packets, String kind) {
        return packets.stream().map(PacketRecord.class::cast).filter(p -> p.kind().equals(kind)).toList();
    }

    @Test
    void blockChangeAfterSpawnProducesOneContentPacket() {
        VirtualDisplayEntity display = display(VirtualEntityType.BLOCK_DISPLAY);
        display.buildSpawnPackets(display.position());

        display.setBlock(Material.STONE, null);
        List<Object> flush = display.buildDirtyMetadataPackets();

        assertEquals(1, flush.size());
        PacketRecord content = ofKind(flush, "CONTENT_DISPLAY").get(0);
        assertEquals(777_002, content.entityId());
        assertEquals(Material.STONE, content.detail());
        assertTrue(display.buildDirtyMetadataPackets().isEmpty(), "the change is sent once");
    }

    @Test
    void blockDataWinsAndRepeatedValueSendsNothing() {
        VirtualDisplayEntity display = display(VirtualEntityType.BLOCK_DISPLAY);
        display.setBlock(Material.OAK_STAIRS, "minecraft:oak_stairs[facing=north]");
        display.buildDirtyMetadataPackets();

        display.setBlock(Material.OAK_STAIRS, "minecraft:oak_stairs[facing=north]");

        assertTrue(display.buildDirtyMetadataPackets().isEmpty());
    }

    @Test
    void itemChangeAfterSpawnProducesOneContentPacketAndSameValueNone() {
        VirtualDisplayEntity display = display(VirtualEntityType.ITEM_DISPLAY);
        display.buildSpawnPackets(display.position());
        ItemStack item = new StubItem();

        display.setItem(item, ItemDisplay.ItemDisplayTransform.HEAD);
        List<Object> flush = display.buildDirtyMetadataPackets();

        assertEquals(1, flush.size());
        assertEquals(item, ofKind(flush, "CONTENT_DISPLAY").get(0).detail());

        display.setItem(item, ItemDisplay.ItemDisplayTransform.HEAD);
        assertTrue(display.buildDirtyMetadataPackets().isEmpty());

        display.setItem(item, ItemDisplay.ItemDisplayTransform.GUI);
        assertEquals(1, display.buildDirtyMetadataPackets().size(), "a new display context is a change");
    }

    @Test
    void clearingTheItemIsSentAsAChange() {
        VirtualDisplayEntity display = display(VirtualEntityType.ITEM_DISPLAY);
        display.setItem(new StubItem(), ItemDisplay.ItemDisplayTransform.FIXED);
        display.buildDirtyMetadataPackets();

        display.setItem(null, ItemDisplay.ItemDisplayTransform.FIXED);

        List<Object> flush = display.buildDirtyMetadataPackets();
        assertEquals(1, ofKind(flush, "CONTENT_DISPLAY").size());
        assertEquals(null, ofKind(flush, "CONTENT_DISPLAY").get(0).detail());
    }

    @Test
    void resyncCarriesTheCurrentContentAndDoesNotConsumeThePendingChange() {
        VirtualDisplayEntity display = display(VirtualEntityType.BLOCK_DISPLAY);
        display.setBlock(Material.GOLD_BLOCK, null);

        List<Object> resync = display.buildResyncMetadataPackets(0);

        assertEquals(Material.GOLD_BLOCK, ofKind(resync, "CONTENT_DISPLAY").get(0).detail());
        assertEquals(1, ofKind(display.buildDirtyMetadataPackets(), "CONTENT_DISPLAY").size(),
                "viewers that were not resynced still get the change");
    }

    @Test
    void teleportDurationChangeIsSentLive() {
        VirtualDisplayEntity display = display(VirtualEntityType.BLOCK_DISPLAY);

        display.setTeleportDuration(4);
        List<PacketRecord> sent = ofKind(display.buildDirtyMetadataPackets(), "TELEPORT_DISPLAY");

        assertEquals(1, sent.size());
        assertEquals(4, sent.get(0).detail());

        display.setTeleportDuration(4);
        assertTrue(display.buildDirtyMetadataPackets().isEmpty());

        display.setTeleportDuration(0);
        assertEquals(0, ofKind(display.buildDirtyMetadataPackets(), "TELEPORT_DISPLAY").get(0).detail());
        assertEquals(0, ofKind(display.buildResyncMetadataPackets(0), "TELEPORT_DISPLAY").get(0).detail(),
                "a resync resets a client that saw the earlier duration");
    }

    @Test
    void textDisplayHasNoContentPacket() {
        VirtualDisplayEntity display = display(VirtualEntityType.TEXT_DISPLAY);

        assertTrue(ofKind(display.buildResyncMetadataPackets(0), "CONTENT_DISPLAY").isEmpty());
    }
}
