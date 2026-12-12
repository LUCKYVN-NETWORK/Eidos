package me.stella.eidos.nms.common.compose;

import me.stella.eidos.nms.common.contract.MetaField;
import me.stella.eidos.nms.common.testsupport.RecordingPackets;
import me.stella.eidos.nms.common.testsupport.RecordingPackets.Meta;
import me.stella.eidos.nms.common.testsupport.RecordingPackets.Pkt;
import me.stella.eidos.runtime.entity.VirtualEntityType;
import me.stella.eidos.runtime.model.ArmorStandState;
import me.stella.eidos.runtime.model.DisplayAppearance;
import me.stella.eidos.runtime.model.EntityPosition;
import me.stella.eidos.runtime.model.TextAppearance;
import me.stella.eidos.runtime.model.Transform;
import net.kyori.adventure.text.Component;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

class EntityPacketComposerTest {

    private static final UUID WORLD = UUID.randomUUID();
    private static final UUID ENTITY = UUID.randomUUID();
    private static final EntityPosition ORIGIN = EntityPosition.of(WORLD, 1, 64, 2);

    private final RecordingPackets packets = new RecordingPackets();
    private final EntityPacketComposer composer = new EntityPacketComposer(packets);

    @Test
    void armorStandSpawnWritesAddThenElevenMetadataFieldsAndNoExtrasByDefault() {
        List<Object> out = composer.armorStandSpawn(7, ENTITY, ORIGIN, ArmorStandState.DEFAULT);

        assertEquals(2, out.size());
        assertEquals("add", ((Pkt) out.get(0)).kind());
        assertEquals(VirtualEntityType.ARMOR_STAND, ((Pkt) out.get(0)).args().get(0));
        Meta meta = (Meta) out.get(1);
        assertEquals(List.of(
                MetaField.ENTITY_FLAGS, MetaField.CUSTOM_NAME, MetaField.CUSTOM_NAME_VISIBLE, MetaField.NO_GRAVITY,
                MetaField.ARMOR_STAND_FLAGS,
                MetaField.ARMOR_STAND_HEAD_POSE, MetaField.ARMOR_STAND_BODY_POSE,
                MetaField.ARMOR_STAND_LEFT_ARM_POSE, MetaField.ARMOR_STAND_RIGHT_ARM_POSE,
                MetaField.ARMOR_STAND_LEFT_LEG_POSE, MetaField.ARMOR_STAND_RIGHT_LEG_POSE
        ), meta.fields());
        assertEquals((byte) 0x20, meta.value(MetaField.ENTITY_FLAGS));
        assertEquals((byte) (0x08 | 0x10), meta.value(MetaField.ARMOR_STAND_FLAGS));
        assertEquals("absent", meta.value(MetaField.CUSTOM_NAME));
    }

    @Test
    void armorStandExtrasFollowMetadataInScalePassengersEquipmentOrder() {
        ArmorStandState state = withExtras(2.0d, new int[]{11, 12}, Map.of(EquipmentSlot.HEAD, stubItem()));

        List<Object> out = composer.armorStandSpawn(7, ENTITY, ORIGIN, state);

        assertEquals(List.of("add", "meta", "scale", "passengers", "equipment"), kinds(out));
        assertEquals("[11, 12]", ((Pkt) out.get(3)).args().get(0));
        assertEquals(List.of("meta", "scale", "passengers", "equipment"),
                kinds(composer.armorStandMetadata(7, state)));
    }

    @Test
    void displaySpawnOmitsClientDefaultsAndPositionSyncWhenUnrotated() {
        TextAppearance text = TextAppearance.of(Component.text("hi"));

        List<Object> out = composer.displaySpawn(9, ENTITY, VirtualEntityType.TEXT_DISPLAY, ORIGIN,
                Transform.IDENTITY, DisplayAppearance.DEFAULT, text, null, null, null, 0, 0);

        assertEquals(List.of("add", "meta"), kinds(out));
        assertEquals(List.of(
                MetaField.TEXT_DISPLAY_TEXT, MetaField.TEXT_DISPLAY_LINE_WIDTH, MetaField.TEXT_DISPLAY_BACKGROUND,
                MetaField.TEXT_DISPLAY_OPACITY, MetaField.TEXT_DISPLAY_STYLE
        ), ((Meta) out.get(1)).fields());
    }

    @Test
    void displaySpawnAddsPositionSyncAndNonDefaultFields() {
        EntityPosition rotated = ORIGIN.withRotation(90f, 10f);
        Transform transform = Transform.builder().translation(0f, 1f, 0f).scale(2f).build();
        DisplayAppearance appearance = DisplayAppearance.builder()
                .billboard(DisplayAppearance.Billboard.CENTER).glowing(true, 0xFF0000).build();

        List<Object> out = composer.displaySpawn(9, ENTITY, VirtualEntityType.ITEM_DISPLAY, rotated,
                transform, appearance, null, null, null, stubItem(), 8, 3);

        assertEquals(List.of("add", "sync", "meta"), kinds(out));
        Meta meta = (Meta) out.get(2);
        assertEquals(List.of(
                MetaField.DISPLAY_POS_ROT_DURATION, MetaField.DISPLAY_TRANSLATION, MetaField.DISPLAY_SCALE,
                MetaField.DISPLAY_BILLBOARD, MetaField.ENTITY_FLAGS, MetaField.DISPLAY_GLOW_COLOR,
                MetaField.ITEM_DISPLAY_STACK, MetaField.ITEM_DISPLAY_CONTEXT
        ), meta.fields());
        assertEquals(8, meta.value(MetaField.ITEM_DISPLAY_CONTEXT));
        assertEquals((byte) 3, meta.value(MetaField.DISPLAY_BILLBOARD));
    }

    @Test
    void blockDisplayWithoutResolvableStateSkipsTheField() {
        List<Object> out = composer.displaySpawn(9, ENTITY, VirtualEntityType.BLOCK_DISPLAY, ORIGIN,
                Transform.IDENTITY, DisplayAppearance.DEFAULT, null, null, null, null, 0, 0);

        assertEquals(List.of(), ((Meta) out.get(1)).fields());
    }

    @Test
    void displaySpawnWritesInterpolationDurationOnlyWhenPositive() {
        Transform active = Transform.builder().translation(1f, 0f, 0f).interpolationDuration(3).build();
        List<Object> activeSpawn = composer.displaySpawn(9, ENTITY, VirtualEntityType.BLOCK_DISPLAY, ORIGIN,
                active, DisplayAppearance.DEFAULT, null, null, null, null, 0, 0);

        Meta activeMeta = (Meta) activeSpawn.get(1);
        assertEquals(3, activeMeta.value(MetaField.DISPLAY_INTERPOLATION_DURATION));
        assertFalse(activeMeta.fields().contains(MetaField.DISPLAY_INTERPOLATION_START));

        Meta delta = assertInstanceOf(Meta.class, composer.displayTransform(
                9, active, active.toBuilder().translation(2f, 0f, 0f).build(), true));
        assertEquals(List.of(MetaField.DISPLAY_INTERPOLATION_START, MetaField.DISPLAY_TRANSLATION), delta.fields());

        Transform zero = Transform.builder().translation(1f, 0f, 0f).interpolationDuration(0).build();
        List<Object> zeroSpawn = composer.displaySpawn(9, ENTITY, VirtualEntityType.BLOCK_DISPLAY, ORIGIN,
                zero, DisplayAppearance.DEFAULT, null, null, null, null, 0, 0);
        assertFalse(((Meta) zeroSpawn.get(1)).fields().contains(MetaField.DISPLAY_INTERPOLATION_DURATION));

        List<Object> identitySpawn = composer.displaySpawn(9, ENTITY, VirtualEntityType.BLOCK_DISPLAY, ORIGIN,
                Transform.IDENTITY, DisplayAppearance.DEFAULT, null, null, null, null, 0, 0);
        assertFalse(((Meta) identitySpawn.get(1)).fields().contains(MetaField.DISPLAY_INTERPOLATION_DURATION));
    }

    @Test
    void unchangedTransformProducesNoPacket() {
        Transform t = Transform.builder().translation(1f, 2f, 3f).interpolationDuration(5).build();

        assertNull(composer.displayTransform(3, t, t, false));
    }

    @Test
    void transformUpdateWritesOnlyChangedComponents() {
        Transform before = Transform.builder().translation(1f, 2f, 3f).interpolationDuration(5).build();
        Transform after = Transform.builder().translation(1f, 2f, 4f).interpolationDuration(5).build();

        Meta meta = assertInstanceOf(Meta.class, composer.displayTransform(3, before, after, true));

        assertEquals(List.of(MetaField.DISPLAY_INTERPOLATION_START, MetaField.DISPLAY_TRANSLATION), meta.fields());
        assertEquals(0, meta.value(MetaField.DISPLAY_INTERPOLATION_START));
    }

    @Test
    void firstTransformWritesEveryComponent() {
        Meta meta = (Meta) composer.displayTransform(3, null, Transform.IDENTITY, false);

        assertEquals(List.of(
                MetaField.DISPLAY_INTERPOLATION_DURATION, MetaField.DISPLAY_TRANSLATION, MetaField.DISPLAY_SCALE,
                MetaField.DISPLAY_LEFT_ROTATION, MetaField.DISPLAY_RIGHT_ROTATION
        ), meta.fields());
    }

    @Test
    void appearanceUpdateClampsNegativeInterpolationToZero() {
        Meta meta = (Meta) composer.displayAppearance(3, DisplayAppearance.DEFAULT, -4);

        assertFalse(meta.fields().contains(MetaField.DISPLAY_INTERPOLATION_START));
        assertEquals(0, meta.value(MetaField.DISPLAY_INTERPOLATION_DURATION));
        assertEquals(8, meta.fields().size());
    }

    @Test
    void itemEntitySpawnIsAddMetadataThenZeroMotion() {
        List<Object> out = composer.itemEntitySpawn(4, ENTITY, ORIGIN, stubItem(), false);

        assertEquals(List.of("add", "meta", "motion"), kinds(out));
        assertEquals(true, ((Meta) out.get(1)).value(MetaField.NO_GRAVITY));
        assertEquals(List.of(0.0d, 0.0d, 0.0d), ((Pkt) out.get(2)).args());
    }

    @Test
    void writerRejectsValueOfTheWrongType() {
        assertThrows(IllegalArgumentException.class,
                () -> packets.metadata(1, 1).putFloat(MetaField.ENTITY_FLAGS, 1f));
        assertThrows(IllegalArgumentException.class,
                () -> packets.metadata(1, 1).putInt(MetaField.ITEM_DISPLAY_CONTEXT, 8));
    }

    private static List<String> kinds(List<Object> out) {
        return out.stream().map(p -> p instanceof Pkt pkt ? pkt.kind() : "meta").toList();
    }

    private static ItemStack stubItem() {
        return new ItemStack() {
        };
    }

    private static ArmorStandState withExtras(double scale, int[] passengers, Map<EquipmentSlot, ItemStack> equipment) {
        ArmorStandState d = ArmorStandState.DEFAULT;
        return new ArmorStandState(d.small(), d.marker(), d.noBasePlate(), d.arms(), d.invisible(), d.noGravity(),
                d.customName(), d.customNameVisible(), scale,
                d.headPose(), d.bodyPose(), d.leftArmPose(), d.rightArmPose(), d.leftLegPose(), d.rightLegPose(),
                equipment, passengers);
    }
}
