package me.stella.eidos.nms.v1_21_11.packet;

import me.stella.eidos.effects.hud.BossBarPatch;
import me.stella.eidos.nms.common.contract.PacketKind;
import me.stella.eidos.nms.v1_21_11.PaperBridge2111;
import me.stella.eidos.nms.v1_21_11.codec.Types2111;
import me.stella.eidos.nms.v1_21_11.testsupport.ServerLibs;
import me.stella.eidos.runtime.entity.VirtualEntityType;
import me.stella.eidos.runtime.model.ArmorStandState;
import me.stella.eidos.runtime.model.DisplayAppearance;
import me.stella.eidos.runtime.model.EntityPosition;
import me.stella.eidos.runtime.model.TextAppearance;
import me.stella.eidos.runtime.model.Transform;
import net.kyori.adventure.bossbar.BossBar;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.title.Title;
import net.minecraft.network.protocol.game.ClientboundAddEntityPacket;
import net.minecraft.network.protocol.game.ClientboundBlockUpdatePacket;
import net.minecraft.network.protocol.game.ClientboundBossEventPacket;
import net.minecraft.network.protocol.game.ClientboundBundlePacket;
import net.minecraft.network.protocol.game.ClientboundClearTitlesPacket;
import net.minecraft.network.protocol.game.ClientboundEntityPositionSyncPacket;
import net.minecraft.network.protocol.game.ClientboundInitializeBorderPacket;
import net.minecraft.network.protocol.game.ClientboundMoveEntityPacket;
import net.minecraft.network.protocol.game.ClientboundRemoveEntitiesPacket;
import net.minecraft.network.protocol.game.ClientboundRotateHeadPacket;
import net.minecraft.network.protocol.game.ClientboundSetActionBarTextPacket;
import net.minecraft.network.protocol.game.ClientboundSetChunkCacheRadiusPacket;
import net.minecraft.network.protocol.game.ClientboundSetEntityDataPacket;
import net.minecraft.network.protocol.game.ClientboundSetEntityMotionPacket;
import net.minecraft.network.protocol.game.ClientboundSetSimulationDistancePacket;
import net.minecraft.network.protocol.game.ClientboundSoundPacket;
import net.minecraft.network.protocol.game.ClientboundUpdateAttributesPacket;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.level.block.Blocks;
import org.bukkit.Material;
import org.bukkit.SoundCategory;
import org.bukkit.inventory.EquipmentSlot;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

/** Real-packet contract verification for {@link PaperBridge2111} and its codecs. */
class BridgeAndPackets2111Test {

    @BeforeAll
    static void requireServerLibraries() {
        ServerLibs.assumeAvailable();
        ServerLibs.bootRegistries();
    }

    private static PaperBridge2111 bridge() {
        return new PaperBridge2111();
    }

    @Test
    void bridgeCompatibilityAndIdentityHold() {
        PaperBridge2111 bridge = bridge();
        assertDoesNotThrow(bridge::verifyCompatibility);
        assertEquals("1.21.11", bridge.targetVersion());
        assertEquals(2111, bridge.protocolKey());
        int first = bridge.nextEntityId();
        int second = bridge.nextEntityId();
        assertTrue(second > first, "entity ids must increase");
    }

    @Test
    void armorStandSpawnAndMetadataIncludeScaleOnlyWhenNonDefault() {
        PaperBridge2111 bridge = bridge();
        EntityPosition pos = EntityPosition.of(UUID.randomUUID(), 1.5, 64.0, -2.5);
        ArmorStandState plain = ArmorStandState.DEFAULT;
        List<Object> plainSpawn = bridge.createArmorStandSpawnPackets(10, UUID.randomUUID(), pos, plain);
        assertTrue(plainSpawn.get(0) instanceof ClientboundAddEntityPacket);
        assertTrue(plainSpawn.get(1) instanceof ClientboundSetEntityDataPacket);
        assertFalse(plainSpawn.stream().anyMatch(ClientboundUpdateAttributesPacket.class::isInstance));

        ArmorStandState scaled = ArmorStandState.builder()
                .customName(Component.text("Guard"))
                .customNameVisible(true)
                .small(true)
                .arms(true)
                .scale(1.5d)
                .headPose(10f, 20f, 30f)
                .build();
        List<Object> scaledSpawn = bridge.createArmorStandSpawnPackets(11, UUID.randomUUID(), pos, scaled);
        assertTrue(scaledSpawn.stream().anyMatch(ClientboundUpdateAttributesPacket.class::isInstance));
        List<Object> meta = bridge.createArmorStandMetadataPackets(11, scaled);
        assertTrue(meta.get(0) instanceof ClientboundSetEntityDataPacket);
        assertTrue(meta.stream().anyMatch(ClientboundUpdateAttributesPacket.class::isInstance));
    }

    @Test
    void displaySpawnTransformDiffingAppearanceAndTextWork() {
        PaperBridge2111 bridge = bridge();
        EntityPosition rotated = new EntityPosition(UUID.randomUUID(), 0.0, 70.0, 0.0, 45.0f, -15.0f);
        Transform transform = Transform.builder()
                .translation(0.5f, 1.0f, 0.0f)
                .scale(2.0f)
                .interpolationDuration(4)
                .build();
        DisplayAppearance appearance = DisplayAppearance.builder()
                .billboard(DisplayAppearance.Billboard.CENTER)
                .brightness(15, 15)
                .glowing(true, 0x00FF88)
                .shadow(0.5f, 0.8f)
                .viewRange(1.5f)
                .cullingBounds(2.0f, 3.0f)
                .build();
        TextAppearance text = TextAppearance.builder(Component.text("Hello"))
                .lineWidth(120)
                .backgroundArgb(0x80000000)
                .alpha(200)
                .shadow(true)
                .build();

        List<Object> spawn = bridge.createDisplaySpawnPackets(
                20, UUID.randomUUID(), VirtualEntityType.TEXT_DISPLAY, rotated,
                transform, appearance, text, null, null, null, 8, 3);
        assertEquals(3, spawn.size());
        assertInstanceOf(ClientboundAddEntityPacket.class, spawn.get(0));
        assertInstanceOf(ClientboundEntityPositionSyncPacket.class, spawn.get(1));
        assertInstanceOf(ClientboundSetEntityDataPacket.class, spawn.get(2));

        assertNull(bridge.createDisplayTransformPacket(20, transform, transform, false));
        Transform rescaled = transform.toBuilder().scale(3.0f).build();
        ClientboundSetEntityDataPacket diff = (ClientboundSetEntityDataPacket)
                bridge.createDisplayTransformPacket(20, transform, rescaled, true);
        assertNotNull(diff);
        assertEquals(2, diff.packedItems().size(), "interpolation start + scale only");

        assertInstanceOf(ClientboundSetEntityDataPacket.class,
                bridge.createDisplayAppearancePacket(20, appearance, 4));
        assertInstanceOf(ClientboundSetEntityDataPacket.class,
                bridge.createDisplayTextPacket(20, text));
    }

    @Test
    void itemEntitySpawnAndMetadataUseRealPackets() {
        PaperBridge2111 bridge = bridge();
        List<Object> spawn = bridge.createItemEntitySpawnPackets(
                30, UUID.randomUUID(), EntityPosition.of(UUID.randomUUID(), 2, 65, 3), null, false);
        assertEquals(3, spawn.size());
        assertInstanceOf(ClientboundAddEntityPacket.class, spawn.get(0));
        assertInstanceOf(ClientboundSetEntityDataPacket.class, spawn.get(1));
        assertInstanceOf(ClientboundSetEntityMotionPacket.class, spawn.get(2));
        assertInstanceOf(ClientboundSetEntityDataPacket.class,
                bridge.createItemEntityMetadataPacket(30, null, true));
    }

    @Test
    void movementHeadRotationRemoveAndMotionPacketsDecodeCleanly() {
        PaperBridge2111 bridge = bridge();
        assertInstanceOf(ClientboundMoveEntityPacket.Pos.class,
                bridge.createRelativeMovePacket(40, (short) 100, (short) 0, (short) 0, (byte) 0, (byte) 0, true, false));
        assertInstanceOf(ClientboundMoveEntityPacket.Rot.class,
                bridge.createRelativeMovePacket(40, (short) 0, (short) 0, (short) 0, (byte) 64, (byte) 0, false, true));
        assertInstanceOf(ClientboundMoveEntityPacket.PosRot.class,
                bridge.createRelativeMovePacket(40, (short) 100, (short) 0, (short) 0, (byte) 64, (byte) 16, true, true));

        ClientboundEntityPositionSyncPacket sync = (ClientboundEntityPositionSyncPacket)
                bridge.createPositionSyncPacket(40, 1.0, 64.0, 2.0, 90.0f, -30.0f);
        assertEquals(40, sync.id());
        assertEquals(1.0, sync.values().position().x);

        ClientboundRotateHeadPacket head = (ClientboundRotateHeadPacket) bridge.createHeadRotationPacket(40, 90.0f);
        assertEquals(90.0f, head.getYHeadRot(), 2.0f);

        ClientboundRemoveEntitiesPacket remove = (ClientboundRemoveEntitiesPacket)
                bridge.createRemoveEntitiesPacket(new int[]{40, 41});
        assertEquals(List.of(40, 41), remove.getEntityIds());

        ClientboundSetEntityMotionPacket motion = (ClientboundSetEntityMotionPacket)
                bridge.createEntityMotionPacket(40, 0.5, -0.25, 0.125);
        assertEquals(40, motion.getId());
        assertEquals(0.5, motion.getMovement().x, 0.01);
        assertEquals(-0.25, motion.getMovement().y, 0.01);
        assertEquals(0.125, motion.getMovement().z, 0.01);
    }

    @Test
    void soundByKeyRespectsIdentifierAndRejectsInvalidOnes() {
        PaperBridge2111 bridge = bridge();
        ClientboundSoundPacket sound = (ClientboundSoundPacket) bridge.createSoundPacketByKey(
                "custom:boss.roar", SoundCategory.HOSTILE, 5.0, 64.0, -3.0, 1.2f, 0.9f, 42L);
        assertNotNull(sound);
        assertEquals("custom:boss.roar", sound.getSound().value().location().toString());
        assertEquals(SoundSource.HOSTILE, sound.getSource());
        assertEquals(1.2f, sound.getVolume(), 0.001f);
        assertEquals(0.9f, sound.getPitch(), 0.001f);
        assertEquals(42L, sound.getSeed());
        assertNull(bridge.createSoundPacketByKey("INVALID KEY!!", SoundCategory.MASTER, 0, 64, 0, 1f, 1f, 0L));
    }

    @Test
    void hudWorldBorderBlockAndDistancePacketsBuildCorrectly() {
        PaperBridge2111 bridge = bridge();
        assertInstanceOf(ClientboundSetActionBarTextPacket.class, bridge.createActionBarPacket(Component.text("AB")));
        List<Object> titles = bridge.createTitlePackets(Title.title(
                Component.text("T"), Component.text("S"),
                Title.Times.times(Duration.ofMillis(250), Duration.ofSeconds(1), Duration.ofMillis(250))));
        assertEquals(1, titles.size());
        assertInstanceOf(ClientboundBundlePacket.class, titles.get(0));
        assertEquals(3, bridge.packetCount(titles));
        assertInstanceOf(ClientboundClearTitlesPacket.class, bridge.createClearTitlePacket(true));

        UUID barId = UUID.randomUUID();
        Set<BossBar.Flag> allFlags = EnumSet.allOf(BossBar.Flag.class);
        for (BossBarPatch.Operation op : BossBarPatch.Operation.values()) {
            BossBarPatch patch = new BossBarPatch(barId, op, Component.text("Bar"), 0.5f,
                    BossBar.Color.PURPLE, BossBar.Overlay.PROGRESS, allFlags);
            assertInstanceOf(ClientboundBossEventPacket.class, bridge.createBossBarPacket(patch));
        }

        ClientboundInitializeBorderPacket borderPkt = assertInstanceOf(
                ClientboundInitializeBorderPacket.class, bridge.createScreenTintPacket(10.0, -20.0, 50));
        assertTrue(borderPkt.getNewSize() > 0.0);
        assertTrue(borderPkt.getWarningBlocks() > 0);

        ClientboundBlockUpdatePacket stone = (ClientboundBlockUpdatePacket)
                bridge.createFakeBlockPacket(1, 64, 2, Material.STONE, null);
        assertEquals(Blocks.STONE.defaultBlockState(), stone.getBlockState());
        ClientboundBlockUpdatePacket fallback = (ClientboundBlockUpdatePacket)
                bridge.createFakeBlockPacket(1, 64, 2, Material.STONE, "bad[block=data");
        assertEquals(Blocks.STONE.defaultBlockState(), fallback.getBlockState());
        ClientboundBlockUpdatePacket nonBlock = (ClientboundBlockUpdatePacket)
                bridge.createFakeBlockPacket(1, 64, 2, Material.DIAMOND_SWORD, null);
        assertEquals(Blocks.AIR.defaultBlockState(), nonBlock.getBlockState());
        assertNull(bridge.createFakeBlockPacket(1, 64, 2, null, null));

        ClientboundSetChunkCacheRadiusPacket view = (ClientboundSetChunkCacheRadiusPacket)
                bridge.createChunkRenderDistancePacket(8);
        assertEquals(8, view.getRadius());
        ClientboundSetSimulationDistancePacket sim = (ClientboundSetSimulationDistancePacket)
                bridge.createSimulationDistancePacket(6);
        assertEquals(6, sim.simulationDistance());
    }

    @Test
    void bundleCoalescingAndCodecClassifyRealPackets() {
        PaperBridge2111 bridge = bridge();
        Object p1 = bridge.createRemoveEntitiesPacket(new int[]{1});
        Object p2 = bridge.createHeadRotationPacket(1, 45.0f);
        Object p3 = bridge.createFakeBlockPacket(0, 64, 0, Material.STONE, null);

        List<Object> single = bridge.coalesceBounded(List.of(p1), 128);
        assertEquals(List.of(p1), single);

        List<Object> bundled = bridge.coalesceBounded(List.of(p1, p2), 128);
        assertEquals(1, bundled.size());
        ClientboundBundlePacket bundle = assertInstanceOf(ClientboundBundlePacket.class, bundled.get(0));
        assertEquals(2, bridge.packetCount(List.of(bundle)));

        List<Object> flattened = bridge.coalesceBounded(List.of(bundle, p3), 2);
        assertEquals(2, flattened.size(), "3 packets with max 2 per bundle splits into 2 sends");
        assertEquals(3, bridge.packetCount(flattened));
        assertTrue(bridge.estimatePacketBytes(bundle) > 0);

        BundleCodec2111 codec = new BundleCodec2111();
        assertEquals(PacketKind.BUNDLE, codec.kind(bundle));
        assertEquals(PacketKind.REMOVE_ENTITIES, codec.kind(p1));
        assertEquals(PacketKind.HEAD_ROTATION, codec.kind(p2));
        assertEquals(PacketKind.BLOCK_UPDATE, codec.kind(p3));
        Object meta = bridge.createArmorStandMetadataPackets(1, ArmorStandState.DEFAULT).get(0);
        assertEquals(PacketKind.METADATA, codec.kind(meta));
        assertTrue(codec.metadataFieldCount(meta) > 0);
    }

    @Test
    void typeMappingsCoverAllSupportedValuesIncludingSaddle() {
        for (EquipmentSlot slot : EquipmentSlot.values()) {
            assertNotNull(Types2111.slot(slot));
        }
        assertEquals(net.minecraft.world.entity.EquipmentSlot.SADDLE, Types2111.slot(EquipmentSlot.SADDLE));
        for (SoundCategory category : SoundCategory.values()) {
            assertEquals(category.name(), Types2111.soundSource(category).name());
        }
        assertEquals(SoundSource.MASTER, Types2111.soundSource(null));
        assertEquals(EntityType.ARMOR_STAND, Types2111.entityType(VirtualEntityType.ARMOR_STAND));
        assertEquals(EntityType.BLOCK_DISPLAY, Types2111.entityType(VirtualEntityType.BLOCK_DISPLAY));
        assertEquals(EntityType.ITEM_DISPLAY, Types2111.entityType(VirtualEntityType.ITEM_DISPLAY));
        assertEquals(EntityType.TEXT_DISPLAY, Types2111.entityType(VirtualEntityType.TEXT_DISPLAY));
        assertEquals(EntityType.ITEM, Types2111.entityType(VirtualEntityType.ITEM));
    }
}
