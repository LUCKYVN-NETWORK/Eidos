package me.stella.eidos.nms.v26_3.packet;

import me.stella.eidos.effects.hud.BossBarPatch;
import me.stella.eidos.nms.common.contract.PacketKind;
import me.stella.eidos.nms.v26_3.PaperBridge263;
import me.stella.eidos.nms.v26_3.codec.Types263;
import me.stella.eidos.nms.v26_3.testsupport.ServerLibs;
import me.stella.eidos.runtime.entity.VirtualEntityType;
import me.stella.eidos.runtime.model.ArmorStandState;
import net.kyori.adventure.bossbar.BossBar;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.title.Title;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.network.protocol.game.ClientboundAddEntityPacket;
import net.minecraft.network.protocol.game.ClientboundBundlePacket;
import net.minecraft.network.protocol.game.ClientboundLevelParticlesPacket;
import net.minecraft.network.protocol.game.ClientboundSetEquipmentPacket;
import net.minecraft.network.protocol.game.ClientboundSoundPacket;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.EntityTypes;
import org.bukkit.Material;
import org.bukkit.SoundCategory;
import org.bukkit.craftbukkit.inventory.CraftItemStack;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Field;
import java.time.Duration;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

/** Entity ids, packet classification and the Bukkit/Eidos to server enum mappings. */
class Mappings263Test {

    @BeforeAll
    static void requireServerLibraries() {
        ServerLibs.assumeAvailable();
        ServerLibs.bootRegistries();
    }

    @Test
    void entityIdsComeFromTheServerCounterAndSkipZero() throws Exception {
        Field field = ServerLevel.class.getDeclaredField("ENTITY_COUNTER");
        field.setAccessible(true);
        AtomicInteger counter = (AtomicInteger) field.get(null);
        PaperBridge263 bridge = new PaperBridge263();
        int saved = counter.get();
        try {
            int id = bridge.nextEntityId();
            assertEquals(saved + 1, id);
            assertEquals(id, counter.get());

            counter.set(saved + 1_000); // ids the server handed out in between are never reused
            assertEquals(saved + 1_001, bridge.nextEntityId());

            counter.set(Integer.MAX_VALUE);
            assertEquals(Integer.MIN_VALUE, bridge.nextEntityId());

            counter.set(-1);
            assertEquals(1, bridge.nextEntityId(), "0 is never an entity id");
            assertEquals(1, counter.get());
        } finally {
            counter.set(saved + 10_000);
        }
    }

    @Test
    void everyPacketTheBridgeBuildsIsClassified() {
        PaperBridge263 bridge = new PaperBridge263();
        BundleCodec263 codec = new BundleCodec263();
        Set<PacketKind> seen = EnumSet.noneOf(PacketKind.class);
        // Keyed by identity: hashing a packet record would serialize its text components.
        Map<Object, PacketKind> expected = new IdentityHashMap<>();

        expected.put(bridge.createAddEntityPacket(1, UUID.randomUUID(), VirtualEntityType.ARMOR_STAND,
                0, 64, 0, 0f, 0f), PacketKind.ADD_ENTITY);
        expected.put(bridge.createPositionSyncPacket(1, 0, 64, 0, 0f, 0f), PacketKind.POSITION_SYNC);
        for (boolean[] flags : new boolean[][]{{true, false}, {false, true}, {true, true}}) {
            expected.put(bridge.createRelativeMovePacket(1, (short) 1, (short) 1, (short) 1, (byte) 1, (byte) 1,
                    flags[0], flags[1]), PacketKind.RELATIVE_MOVE);
        }
        expected.put(bridge.createHeadRotationPacket(1, 10f), PacketKind.HEAD_ROTATION);
        expected.put(bridge.createRemoveEntitiesPacket(new int[]{1}), PacketKind.REMOVE_ENTITIES);
        expected.put(bridge.createArmorStandMetadataPackets(1, ArmorStandState.DEFAULT).get(0), PacketKind.METADATA);
        expected.put(bridge.createEntityMotionPacket(1, 0.1, 0.2, 0.3), PacketKind.MOTION);
        expected.put(bridge.createPassengersPacket(1, new int[]{2}), PacketKind.PASSENGERS);
        expected.put(bridge.createEquipmentPacket(1, Map.of(EquipmentSlot.HEAD, emptyStack())), PacketKind.EQUIPMENT);
        expected.put(bridge.createArmorStandScalePacket(1, 2.0), PacketKind.ATTRIBUTES);
        expected.put(bridge.createSoundPacketByKey("custom:a", SoundCategory.MASTER, 0, 64, 0, 1f, 1f, 0L),
                PacketKind.SOUND);
        // Built directly: Bukkit's particle and sound registries only exist on a running server.
        expected.put(new ClientboundLevelParticlesPacket(ParticleTypes.FLAME, false, false,
                0, 64, 0, 0f, 0f, 0f, 0f, 1), PacketKind.PARTICLE);
        expected.put(bridge.createActionBarPacket(Component.text("a")), PacketKind.HUD_TEXT);

        List<Object> titles = bridge.createTitlePackets(Title.title(Component.text("t"), Component.text("s"),
                Title.Times.times(Duration.ofSeconds(1), Duration.ofSeconds(1), Duration.ofSeconds(1))));
        assertEquals(PacketKind.BUNDLE, codec.kind(titles.get(0)));
        seen.add(PacketKind.BUNDLE);
        List<Object> inner = new ArrayList<>();
        ((ClientboundBundlePacket) titles.get(0)).subPackets().forEach(inner::add);
        assertEquals(3, inner.size());
        expected.put(inner.get(0), PacketKind.OTHER); // title times
        expected.put(inner.get(1), PacketKind.HUD_TEXT); // subtitle
        expected.put(inner.get(2), PacketKind.HUD_TEXT); // title

        expected.put(bridge.createClearTitlePacket(true), PacketKind.OTHER);
        for (BossBarPatch.Operation operation : BossBarPatch.Operation.values()) {
            expected.put(bridge.createBossBarPacket(new BossBarPatch(UUID.randomUUID(), operation,
                    Component.text("b"), 0.5f, BossBar.Color.RED, BossBar.Overlay.PROGRESS,
                    EnumSet.noneOf(BossBar.Flag.class))), PacketKind.BOSS_BAR);
        }
        expected.put(bridge.createScreenTintPacket(0, 0, 5), PacketKind.WORLD_BORDER);
        expected.put(bridge.createFakeBlockPacket(0, 64, 0, Material.STONE, null), PacketKind.BLOCK_UPDATE);
        expected.put(bridge.createChunkRenderDistancePacket(8), PacketKind.OTHER);
        expected.put(bridge.createSimulationDistancePacket(8), PacketKind.OTHER);

        expected.forEach((packet, kind) -> {
            assertNotNull(packet, kind.name());
            assertEquals(kind, codec.kind(packet), packet.getClass().getSimpleName());
            seen.add(kind);
        });
        assertEquals(EnumSet.allOf(PacketKind.class), seen, "a packet kind without a sample");
    }

    /** An item stack the offline server can copy: a mirror of the server's empty stack. */
    private static ItemStack emptyStack() {
        return CraftItemStack.asBukkitMirror(net.minecraft.world.item.ItemStack.EMPTY);
    }

    @Test
    void everyEquipmentSlotMapsToItsOwnServerSlot() {
        Map<EquipmentSlot, net.minecraft.world.entity.EquipmentSlot> expected = new EnumMap<>(EquipmentSlot.class);
        expected.put(EquipmentSlot.HAND, net.minecraft.world.entity.EquipmentSlot.MAINHAND);
        expected.put(EquipmentSlot.OFF_HAND, net.minecraft.world.entity.EquipmentSlot.OFFHAND);
        expected.put(EquipmentSlot.FEET, net.minecraft.world.entity.EquipmentSlot.FEET);
        expected.put(EquipmentSlot.LEGS, net.minecraft.world.entity.EquipmentSlot.LEGS);
        expected.put(EquipmentSlot.CHEST, net.minecraft.world.entity.EquipmentSlot.CHEST);
        expected.put(EquipmentSlot.HEAD, net.minecraft.world.entity.EquipmentSlot.HEAD);
        expected.put(EquipmentSlot.BODY, net.minecraft.world.entity.EquipmentSlot.BODY);
        expected.put(EquipmentSlot.SADDLE, net.minecraft.world.entity.EquipmentSlot.SADDLE);
        assertEquals(EnumSet.allOf(EquipmentSlot.class), expected.keySet());
        assertEquals(expected.size(), new HashSet<>(expected.values()).size());

        PaperBridge263 bridge = new PaperBridge263();
        expected.forEach((slot, nms) -> {
            assertEquals(nms, Types263.slot(slot), slot.name());
            ClientboundSetEquipmentPacket packet = (ClientboundSetEquipmentPacket)
                    bridge.createEquipmentPacket(4, Map.of(slot, emptyStack()));
            assertEquals(4, packet.getEntity());
            assertEquals(List.of(nms), packet.getSlots().stream().map(pair -> pair.getFirst()).toList(), slot.name());
        });
    }

    @Test
    void everySoundCategoryMapsToTheSameNamedSource() {
        PaperBridge263 bridge = new PaperBridge263();
        Set<SoundSource> mapped = EnumSet.noneOf(SoundSource.class);
        for (SoundCategory category : SoundCategory.values()) {
            SoundSource expected = SoundSource.valueOf(category.name());
            assertEquals(expected, Types263.soundSource(category), category.name());
            ClientboundSoundPacket packet = (ClientboundSoundPacket)
                    bridge.createSoundPacketByKey("custom:a", category, 0, 64, 0, 1f, 1f, 0L);
            assertEquals(expected, packet.getSource(), category.name());
            mapped.add(expected);
        }
        assertEquals(SoundSource.UI, Types263.soundSource(SoundCategory.UI));
        assertEquals(EnumSet.allOf(SoundSource.class), mapped, "a client volume slider no category reaches");
    }

    @Test
    void everyVirtualEntityTypeSpawnsItsOwnServerTypeAtTheGivenPose() {
        Map<VirtualEntityType, EntityType<?>> expected = new EnumMap<>(VirtualEntityType.class);
        expected.put(VirtualEntityType.ARMOR_STAND, EntityTypes.ARMOR_STAND);
        expected.put(VirtualEntityType.BLOCK_DISPLAY, EntityTypes.BLOCK_DISPLAY);
        expected.put(VirtualEntityType.ITEM_DISPLAY, EntityTypes.ITEM_DISPLAY);
        expected.put(VirtualEntityType.TEXT_DISPLAY, EntityTypes.TEXT_DISPLAY);
        expected.put(VirtualEntityType.ITEM, EntityTypes.ITEM);
        assertEquals(EnumSet.allOf(VirtualEntityType.class), expected.keySet());
        assertEquals(expected.size(), new HashSet<>(expected.values()).size());

        PaperBridge263 bridge = new PaperBridge263();
        UUID uuid = UUID.randomUUID();
        expected.forEach((type, nms) -> {
            ClientboundAddEntityPacket add = (ClientboundAddEntityPacket)
                    bridge.createAddEntityPacket(9, uuid, type, 1.25, -63.5, -3.75, 90.0f, -45.0f);
            assertSame(nms, add.getType(), type.name());
            assertEquals(9, add.getId());
            assertEquals(uuid, add.getUUID());
            assertEquals(1.25, add.getX());
            assertEquals(-63.5, add.getY());
            assertEquals(-3.75, add.getZ());
            assertEquals(90.0f, add.getYRot(), 0.0f, "yaw");
            assertEquals(-45.0f, add.getXRot(), 0.0f, "pitch");
        });
    }
}
