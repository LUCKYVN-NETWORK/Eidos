package me.stella.eidos.nms.v1_21_11.packet;

import me.stella.eidos.nms.v1_21_11.PaperBridge2111;
import me.stella.eidos.nms.v1_21_11.testsupport.ServerLibs;
import me.stella.eidos.runtime.entity.VirtualEntityType;
import net.minecraft.network.protocol.game.ClientboundSetEntityDataPacket;
import net.minecraft.network.syncher.EntityDataAccessor;
import net.minecraft.network.syncher.SynchedEntityData;
import net.minecraft.world.entity.Display;
import net.minecraft.world.item.ItemDisplayContext;
import net.minecraft.world.level.block.Blocks;
import org.bukkit.Material;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Field;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** A display content update is the metadata a vanilla server would send: the display's own data accessors. */
class DisplayContentPacketTest {

    @BeforeAll
    static void requireServerLibraries() {
        ServerLibs.assumeAvailable();
        ServerLibs.bootRegistries();
    }

    private static int accessorId(Class<?> owner, String field) throws Exception {
        Field f = owner.getDeclaredField(field);
        f.setAccessible(true);
        return ((EntityDataAccessor<?>) f.get(null)).id();
    }

    private static SynchedEntityData.DataValue<?> value(ClientboundSetEntityDataPacket packet, int id) {
        return packet.packedItems().stream().filter(v -> v.id() == id).findFirst().orElse(null);
    }

    @Test
    void blockContentCarriesTheBlockStateAccessor() throws Exception {
        PaperBridge2111 bridge = new PaperBridge2111();

        ClientboundSetEntityDataPacket packet = (ClientboundSetEntityDataPacket) bridge.createDisplayContentPacket(
                9, VirtualEntityType.BLOCK_DISPLAY, Material.STONE, null, null, 8);

        assertEquals(9, packet.id());
        assertEquals(1, packet.packedItems().size());
        assertEquals(Blocks.STONE.defaultBlockState(),
                value(packet, accessorId(Display.BlockDisplay.class, "DATA_BLOCK_STATE_ID")).value());
    }

    @Test
    void clearedBlockIsSentAsAir() throws Exception {
        PaperBridge2111 bridge = new PaperBridge2111();

        ClientboundSetEntityDataPacket packet = (ClientboundSetEntityDataPacket) bridge.createDisplayContentPacket(
                9, VirtualEntityType.BLOCK_DISPLAY, null, null, null, 8);

        assertEquals(Blocks.AIR.defaultBlockState(),
                value(packet, accessorId(Display.BlockDisplay.class, "DATA_BLOCK_STATE_ID")).value());
    }

    @Test
    void itemContentCarriesEmptyStackAndContextIncludingOnShelfAndClamping() throws Exception {
        PaperBridge2111 bridge = new PaperBridge2111();

        ClientboundSetEntityDataPacket guiPacket = (ClientboundSetEntityDataPacket) bridge.createDisplayContentPacket(
                9, VirtualEntityType.ITEM_DISPLAY, null, null, null, ItemDisplayContext.GUI.getId());
        assertEquals(2, guiPacket.packedItems().size());
        Object stack = value(guiPacket, accessorId(Display.ItemDisplay.class, "DATA_ITEM_STACK_ID")).value();
        assertTrue(((net.minecraft.world.item.ItemStack) stack).isEmpty(), "a cleared item is an empty stack");
        assertEquals(ItemDisplayContext.GUI.getId(),
                value(guiPacket, accessorId(Display.ItemDisplay.class, "DATA_ITEM_DISPLAY_ID")).value());

        ClientboundSetEntityDataPacket shelfPacket = (ClientboundSetEntityDataPacket) bridge.createDisplayContentPacket(
                9, VirtualEntityType.ITEM_DISPLAY, null, null, null, ItemDisplayContext.ON_SHELF.getId());
        assertEquals(ItemDisplayContext.ON_SHELF.getId(),
                value(shelfPacket, accessorId(Display.ItemDisplay.class, "DATA_ITEM_DISPLAY_ID")).value());

        ClientboundSetEntityDataPacket clampedPacket = (ClientboundSetEntityDataPacket) bridge.createDisplayContentPacket(
                9, VirtualEntityType.ITEM_DISPLAY, null, null, null, 999);
        assertEquals((byte) 0,
                value(clampedPacket, accessorId(Display.ItemDisplay.class, "DATA_ITEM_DISPLAY_ID")).value());
    }

    @Test
    void textDisplayHasNoContentPacket() {
        assertNull(new PaperBridge2111().createDisplayContentPacket(
                9, VirtualEntityType.TEXT_DISPLAY, null, null, null, 8));
    }

    @Test
    void teleportDurationCarriesThePosRotAccessor() throws Exception {
        PaperBridge2111 bridge = new PaperBridge2111();

        ClientboundSetEntityDataPacket packet =
                (ClientboundSetEntityDataPacket) bridge.createDisplayTeleportDurationPacket(9, 3);

        assertEquals(3, value(packet, accessorId(Display.class, "DATA_POS_ROT_INTERPOLATION_DURATION_ID")).value());
    }

    @Test
    void malformedBlockDataAndNonBlockMaterialFallBackSafely() throws Exception {
        PaperBridge2111 bridge = new PaperBridge2111();

        ClientboundSetEntityDataPacket withFallback = (ClientboundSetEntityDataPacket) bridge.createDisplayContentPacket(
                9, VirtualEntityType.BLOCK_DISPLAY, Material.STONE, "not:valid[block=data", null, 8);
        assertEquals(Blocks.STONE.defaultBlockState(),
                value(withFallback, accessorId(Display.BlockDisplay.class, "DATA_BLOCK_STATE_ID")).value());

        ClientboundSetEntityDataPacket nonBlock = (ClientboundSetEntityDataPacket) bridge.createDisplayContentPacket(
                9, VirtualEntityType.BLOCK_DISPLAY, Material.DIAMOND_SWORD, null, null, 8);
        assertEquals(Blocks.AIR.defaultBlockState(),
                value(nonBlock, accessorId(Display.BlockDisplay.class, "DATA_BLOCK_STATE_ID")).value());
    }
}
