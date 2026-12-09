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
 * Immutable ArmorStand metadata, poses, equipment, and passenger snapshot.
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

    public Builder toBuilder() {
        return new Builder(this);
    }

    public static Builder builder() {
        return new Builder();
    }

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

        public Builder small(boolean small) {
            this.small = small;
            return this;
        }

        public Builder marker(boolean marker) {
            this.marker = marker;
            return this;
        }

        public Builder noBasePlate(boolean noBasePlate) {
            this.noBasePlate = noBasePlate;
            return this;
        }

        public Builder arms(boolean arms) {
            this.arms = arms;
            return this;
        }

        public Builder invisible(boolean invisible) {
            this.invisible = invisible;
            return this;
        }

        public Builder noGravity(boolean noGravity) {
            this.noGravity = noGravity;
            return this;
        }

        public Builder customName(@Nullable Component customName) {
            this.customName = customName;
            return this;
        }

        public Builder customNameVisible(boolean customNameVisible) {
            this.customNameVisible = customNameVisible;
            return this;
        }

        public Builder scale(double scale) {
            this.scale = Math.max(0.0625d, Math.min(16.0d, scale));
            return this;
        }

        public Builder headPose(float xDeg, float yDeg, float zDeg) {
            this.headPose = new float[]{xDeg, yDeg, zDeg};
            return this;
        }

        public Builder bodyPose(float xDeg, float yDeg, float zDeg) {
            this.bodyPose = new float[]{xDeg, yDeg, zDeg};
            return this;
        }

        public Builder leftArmPose(float xDeg, float yDeg, float zDeg) {
            this.leftArmPose = new float[]{xDeg, yDeg, zDeg};
            return this;
        }

        public Builder rightArmPose(float xDeg, float yDeg, float zDeg) {
            this.rightArmPose = new float[]{xDeg, yDeg, zDeg};
            return this;
        }

        public Builder leftLegPose(float xDeg, float yDeg, float zDeg) {
            this.leftLegPose = new float[]{xDeg, yDeg, zDeg};
            return this;
        }

        public Builder rightLegPose(float xDeg, float yDeg, float zDeg) {
            this.rightLegPose = new float[]{xDeg, yDeg, zDeg};
            return this;
        }

        public Builder equipment(EquipmentSlot slot, @Nullable ItemStack item) {
            Objects.requireNonNull(slot, "slot cannot be null");
            if (item == null) {
                equipment.remove(slot);
            } else {
                equipment.put(slot, item.clone());
            }
            return this;
        }

        public Builder passengers(int... passengerIds) {
            this.passengers = passengerIds == null ? new int[0] : passengerIds.clone();
            return this;
        }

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
