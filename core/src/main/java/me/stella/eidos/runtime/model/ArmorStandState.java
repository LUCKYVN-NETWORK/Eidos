package me.stella.eidos.runtime.model;

import net.kyori.adventure.text.Component;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;
import org.jetbrains.annotations.Nullable;

import java.util.Arrays;
import java.util.EnumMap;
import java.util.Map;
import java.util.Objects;

/**
 * Immutable armor stand state: flags, name, scale, limb poses, equipment and passengers. Arrays and maps are
 * copied in and out, so an instance never changes.
 *
 * @param small             small (half size) stand
 * @param marker            marker stand: no hitbox
 * @param noBasePlate       hide the base plate
 * @param arms              show arms
 * @param invisible         hide the stand itself (equipment and name still show)
 * @param noGravity         sent as the no-gravity flag
 * @param customName        name shown above the stand, or {@code null} for none
 * @param customNameVisible whether the name is shown
 * @param scale             size factor via the scale attribute, 1.0 is normal; the builder clamps it to
 *                          0.0625..16.0, the constructor does not
 * @param headPose          head rotation as {@code {x, y, z}} in degrees; any other array length means zero
 * @param bodyPose          body rotation, same format
 * @param leftArmPose       left arm rotation, same format
 * @param rightArmPose      right arm rotation, same format
 * @param leftLegPose       left leg rotation, same format
 * @param rightLegPose      right leg rotation, same format
 * @param equipment         items per slot; an absent slot is empty
 * @param passengers        protocol entity ids ({@link me.stella.eidos.runtime.entity.VirtualEntity#entityId()}) of
 *                          entities that ride this stand
 */
public record ArmorStandState(
        boolean small,
        boolean marker,
        boolean noBasePlate,
        boolean arms,
        boolean invisible,
        boolean noGravity,
        @Nullable Component customName,
        boolean customNameVisible,
        double scale,
        float[] headPose,
        float[] bodyPose,
        float[] leftArmPose,
        float[] rightArmPose,
        float[] leftLegPose,
        float[] rightLegPose,
        Map<EquipmentSlot, ItemStack> equipment,
        int[] passengers
) {

    private static final float[] ZERO_POSE = {0.0f, 0.0f, 0.0f};

    /** The builder defaults: invisible marker stand, no base plate, no gravity, normal size, zero poses, no equipment or passengers. */
    public static final ArmorStandState DEFAULT = builder().build();

    public ArmorStandState {
        headPose = safePose(headPose);
        bodyPose = safePose(bodyPose);
        leftArmPose = safePose(leftArmPose);
        rightArmPose = safePose(rightArmPose);
        leftLegPose = safePose(leftLegPose);
        rightLegPose = safePose(rightLegPose);
        equipment = equipment == null || equipment.isEmpty() ? Map.of() : Map.copyOf(equipment);
        passengers = passengers == null ? new int[0] : passengers.clone();
    }

    private static float[] safePose(float[] pose) {
        if (pose == null || pose.length != 3) {
            return ZERO_POSE;
        }
        return pose.clone();
    }

    @Override
    public float[] headPose() {
        return headPose.clone();
    }

    @Override
    public float[] bodyPose() {
        return bodyPose.clone();
    }

    @Override
    public float[] leftArmPose() {
        return leftArmPose.clone();
    }

    @Override
    public float[] rightArmPose() {
        return rightArmPose.clone();
    }

    @Override
    public float[] leftLegPose() {
        return leftLegPose.clone();
    }

    @Override
    public float[] rightLegPose() {
        return rightLegPose.clone();
    }

    @Override
    public int[] passengers() {
        return passengers.clone();
    }

    /** Value equality: array components compare by content, so an equal state built anew is equal. */
    @Override
    public boolean equals(Object o) {
        if (this == o) {
            return true;
        }
        if (!(o instanceof ArmorStandState s)) {
            return false;
        }
        return small == s.small && marker == s.marker && noBasePlate == s.noBasePlate && arms == s.arms
                && invisible == s.invisible && noGravity == s.noGravity
                && customNameVisible == s.customNameVisible
                && Double.compare(scale, s.scale) == 0
                && Objects.equals(customName, s.customName)
                && Arrays.equals(headPose, s.headPose)
                && Arrays.equals(bodyPose, s.bodyPose)
                && Arrays.equals(leftArmPose, s.leftArmPose)
                && Arrays.equals(rightArmPose, s.rightArmPose)
                && Arrays.equals(leftLegPose, s.leftLegPose)
                && Arrays.equals(rightLegPose, s.rightLegPose)
                && equipment.equals(s.equipment)
                && Arrays.equals(passengers, s.passengers);
    }

    @Override
    public int hashCode() {
        return stateFingerprint();
    }

    /**
     * Hash over every field, used to suppress equal updates.
     *
     * @return the fingerprint
     */
    public int stateFingerprint() {
        int h = Objects.hash(small, marker, noBasePlate, arms, invisible, noGravity,
                customName, customNameVisible, scale, equipment);
        h = 31 * h + Arrays.hashCode(headPose);
        h = 31 * h + Arrays.hashCode(bodyPose);
        h = 31 * h + Arrays.hashCode(leftArmPose);
        h = 31 * h + Arrays.hashCode(rightArmPose);
        h = 31 * h + Arrays.hashCode(leftLegPose);
        h = 31 * h + Arrays.hashCode(rightLegPose);
        h = 31 * h + Arrays.hashCode(passengers);
        return h;
    }

    /**
     * A builder initialised with this state.
     *
     * @return a new builder
     */
    public Builder toBuilder() {
        return new Builder(this);
    }

    /**
     * Starts a builder holding {@link #DEFAULT}.
     *
     * @return a new builder
     */
    public static Builder builder() {
        return new Builder();
    }

    /** Builder for {@link ArmorStandState}; unset parts keep the defaults of {@link #DEFAULT}. */
    public static final class Builder {
        private boolean small;
        private boolean marker = true;
        private boolean noBasePlate = true;
        private boolean arms;
        private boolean invisible = true;
        private boolean noGravity = true;
        private @Nullable Component customName;
        private boolean customNameVisible;
        private double scale = 1.0d;
        private float[] headPose = ZERO_POSE;
        private float[] bodyPose = ZERO_POSE;
        private float[] leftArmPose = ZERO_POSE;
        private float[] rightArmPose = ZERO_POSE;
        private float[] leftLegPose = ZERO_POSE;
        private float[] rightLegPose = ZERO_POSE;
        private final EnumMap<EquipmentSlot, ItemStack> equipment = new EnumMap<>(EquipmentSlot.class);
        private int[] passengers = new int[0];

        private Builder() {
        }

        private Builder(ArmorStandState state) {
            this.small = state.small;
            this.marker = state.marker;
            this.noBasePlate = state.noBasePlate;
            this.arms = state.arms;
            this.invisible = state.invisible;
            this.noGravity = state.noGravity;
            this.customName = state.customName;
            this.customNameVisible = state.customNameVisible;
            this.scale = state.scale;
            this.headPose = state.headPose;
            this.bodyPose = state.bodyPose;
            this.leftArmPose = state.leftArmPose;
            this.rightArmPose = state.rightArmPose;
            this.leftLegPose = state.leftLegPose;
            this.rightLegPose = state.rightLegPose;
            this.equipment.putAll(state.equipment);
            this.passengers = state.passengers;
        }

        /** Small (half size) stand. */
        public Builder small(boolean small) {
            this.small = small;
            return this;
        }

        /** Marker stand: no hitbox. */
        public Builder marker(boolean marker) {
            this.marker = marker;
            return this;
        }

        /** Hides the base plate. */
        public Builder noBasePlate(boolean noBasePlate) {
            this.noBasePlate = noBasePlate;
            return this;
        }

        /** Shows arms. */
        public Builder arms(boolean arms) {
            this.arms = arms;
            return this;
        }

        /** Hides the stand itself. */
        public Builder invisible(boolean invisible) {
            this.invisible = invisible;
            return this;
        }

        /** Sets the no-gravity flag. */
        public Builder noGravity(boolean noGravity) {
            this.noGravity = noGravity;
            return this;
        }

        /** Name above the stand, or {@code null} for none. */
        public Builder customName(@Nullable Component customName) {
            this.customName = customName;
            return this;
        }

        /** Whether the name is shown. */
        public Builder customNameVisible(boolean customNameVisible) {
            this.customNameVisible = customNameVisible;
            return this;
        }

        /** Size factor, clamped to 0.0625..16.0; 1.0 is normal. */
        public Builder scale(double scale) {
            this.scale = Math.max(0.0625d, Math.min(16.0d, scale));
            return this;
        }

        /** Head rotation in degrees around X, Y and Z. */
        public Builder headPose(float xDeg, float yDeg, float zDeg) {
            this.headPose = new float[]{xDeg, yDeg, zDeg};
            return this;
        }

        /** Body rotation in degrees around X, Y and Z. */
        public Builder bodyPose(float xDeg, float yDeg, float zDeg) {
            this.bodyPose = new float[]{xDeg, yDeg, zDeg};
            return this;
        }

        /** Left arm rotation in degrees around X, Y and Z. */
        public Builder leftArmPose(float xDeg, float yDeg, float zDeg) {
            this.leftArmPose = new float[]{xDeg, yDeg, zDeg};
            return this;
        }

        /** Right arm rotation in degrees around X, Y and Z. */
        public Builder rightArmPose(float xDeg, float yDeg, float zDeg) {
            this.rightArmPose = new float[]{xDeg, yDeg, zDeg};
            return this;
        }

        /** Left leg rotation in degrees around X, Y and Z. */
        public Builder leftLegPose(float xDeg, float yDeg, float zDeg) {
            this.leftLegPose = new float[]{xDeg, yDeg, zDeg};
            return this;
        }

        /** Right leg rotation in degrees around X, Y and Z. */
        public Builder rightLegPose(float xDeg, float yDeg, float zDeg) {
            this.rightLegPose = new float[]{xDeg, yDeg, zDeg};
            return this;
        }

        /** Sets the item in {@code slot} (copied), or clears the slot when {@code item} is {@code null}; the slot is not null. */
        public Builder equipment(EquipmentSlot slot, @Nullable ItemStack item) {
            Objects.requireNonNull(slot, "slot cannot be null");
            if (item == null) {
                equipment.remove(slot);
            } else {
                equipment.put(slot, item.clone());
            }
            return this;
        }

        /** Protocol entity ids of the riders; replaces any earlier list. */
        public Builder passengers(int... passengerIds) {
            this.passengers = passengerIds == null ? new int[0] : passengerIds.clone();
            return this;
        }

        /** Builds the immutable state. */
        public ArmorStandState build() {
            return new ArmorStandState(
                    small, marker, noBasePlate, arms, invisible, noGravity,
                    customName, customNameVisible, scale,
                    headPose, bodyPose, leftArmPose, rightArmPose, leftLegPose, rightLegPose,
                    equipment, passengers
            );
        }
    }
}
