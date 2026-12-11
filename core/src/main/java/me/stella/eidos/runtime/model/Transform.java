package me.stella.eidos.runtime.model;

/**
 * Immutable display entity transformation: translation, scale and two rotations, applied by the client as in a
 * vanilla display entity, plus how long the client animates towards it.
 *
 * @param tx                    translation X in blocks, relative to the entity position
 * @param ty                    translation Y in blocks
 * @param tz                    translation Z in blocks
 * @param sx                    scale along X, 1.0 is unscaled
 * @param sy                    scale along Y
 * @param sz                    scale along Z
 * @param lrx                   left rotation quaternion X (the left rotation is applied after scaling)
 * @param lry                   left rotation quaternion Y
 * @param lrz                   left rotation quaternion Z
 * @param lrw                   left rotation quaternion W; the identity is (0, 0, 0, 1)
 * @param rrx                   right rotation quaternion X (applied before scaling)
 * @param rry                   right rotation quaternion Y
 * @param rrz                   right rotation quaternion Z
 * @param rrw                   right rotation quaternion W
 * @param interpolationDuration ticks (1 tick = 50 ms) the client takes to animate from the previous transform to
 *                              this one; 0 applies it at once
 */
public record Transform(
        float tx, float ty, float tz,
        float sx, float sy, float sz,
        float lrx, float lry, float lrz, float lrw,
        float rrx, float rry, float rrz, float rrw,
        int interpolationDuration
) {

    /** No translation, scale 1, no rotation, no interpolation. */
    public static final Transform IDENTITY = new Transform(
            0.0f, 0.0f, 0.0f,
            1.0f, 1.0f, 1.0f,
            0.0f, 0.0f, 0.0f, 1.0f,
            0.0f, 0.0f, 0.0f, 1.0f,
            0
    );

    /** Whether this part differs from the identity (and is therefore sent). */
    public boolean hasNonDefaultTranslation() {
        return tx != 0.0f || ty != 0.0f || tz != 0.0f;
    }

    /** Whether this part differs from the identity (and is therefore sent). */
    public boolean hasNonDefaultScale() {
        return sx != 1.0f || sy != 1.0f || sz != 1.0f;
    }

    /** Whether this part differs from the identity (and is therefore sent). */
    public boolean hasNonDefaultLeftRotation() {
        return lrx != 0.0f || lry != 0.0f || lrz != 0.0f || lrw != 1.0f;
    }

    /** Whether this part differs from the identity (and is therefore sent). */
    public boolean hasNonDefaultRightRotation() {
        return rrx != 0.0f || rry != 0.0f || rrz != 0.0f || rrw != 1.0f;
    }

    /** Whether {@code other} is non-null and has equal values for this part. */
    public boolean sameTranslation(Transform other) {
        return other != null && tx == other.tx && ty == other.ty && tz == other.tz;
    }

    /** Whether {@code other} is non-null and has equal values for this part. */
    public boolean sameScale(Transform other) {
        return other != null && sx == other.sx && sy == other.sy && sz == other.sz;
    }

    /** Whether {@code other} is non-null and has equal values for this part. */
    public boolean sameLeftRotation(Transform other) {
        return other != null && lrx == other.lrx && lry == other.lry && lrz == other.lrz && lrw == other.lrw;
    }

    /** Whether {@code other} is non-null and has equal values for this part. */
    public boolean sameRightRotation(Transform other) {
        return other != null && rrx == other.rrx && rry == other.rry && rrz == other.rrz && rrw == other.rrw;
    }

    /**
     * A copy with another interpolation duration.
     *
     * @param ticks duration in ticks; negative values become 0
     * @return the new transform, or this one if unchanged
     */
    public Transform withInterpolationDuration(int ticks) {
        int clamped = Math.max(0, ticks);
        if (clamped == this.interpolationDuration) {
            return this;
        }
        return new Transform(tx, ty, tz, sx, sy, sz, lrx, lry, lrz, lrw, rrx, rry, rrz, rrw, clamped);
    }

    /**
     * Starts a builder initialised with this transform.
     *
     * @return a new builder
     */
    public Builder toBuilder() {
        return new Builder(this);
    }

    /**
     * Starts a builder holding the identity transform.
     *
     * @return a new builder
     */
    public static Builder builder() {
        return new Builder();
    }

    /** Builder for {@link Transform}; unset parts keep their identity values. */
    public static final class Builder {
        private float tx, ty, tz;
        private float sx = 1.0f, sy = 1.0f, sz = 1.0f;
        private float lrx, lry, lrz, lrw = 1.0f;
        private float rrx, rry, rrz, rrw = 1.0f;
        private int interpolationDuration;

        private Builder() {
        }

        private Builder(Transform current) {
            this.tx = current.tx;
            this.ty = current.ty;
            this.tz = current.tz;
            this.sx = current.sx;
            this.sy = current.sy;
            this.sz = current.sz;
            this.lrx = current.lrx;
            this.lry = current.lry;
            this.lrz = current.lrz;
            this.lrw = current.lrw;
            this.rrx = current.rrx;
            this.rry = current.rry;
            this.rrz = current.rrz;
            this.rrw = current.rrw;
            this.interpolationDuration = current.interpolationDuration;
        }

        /** Translation in blocks relative to the entity position. */
        public Builder translation(float x, float y, float z) {
            this.tx = x;
            this.ty = y;
            this.tz = z;
            return this;
        }

        /** Scale per axis; 1.0 is unscaled. */
        public Builder scale(float x, float y, float z) {
            this.sx = x;
            this.sy = y;
            this.sz = z;
            return this;
        }

        /** The same scale on all axes. */
        public Builder scale(float uniform) {
            return scale(uniform, uniform, uniform);
        }

        /** Left rotation as a quaternion (x, y, z, w); it should be normalised. */
        public Builder leftRotation(float x, float y, float z, float w) {
            this.lrx = x;
            this.lry = y;
            this.lrz = z;
            this.lrw = w;
            return this;
        }

        /** Left rotation from Euler angles in degrees around X, Y and Z. */
        public Builder leftRotationEulerDegrees(float rx, float ry, float rz) {
            float[] q = eulerToQuaternion(rx, ry, rz);
            return leftRotation(q[0], q[1], q[2], q[3]);
        }

        /** Right rotation as a quaternion (x, y, z, w); it should be normalised. */
        public Builder rightRotation(float x, float y, float z, float w) {
            this.rrx = x;
            this.rry = y;
            this.rrz = z;
            this.rrw = w;
            return this;
        }

        /** Animation length in ticks; negative values become 0. */
        public Builder interpolationDuration(int ticks) {
            this.interpolationDuration = Math.max(0, ticks);
            return this;
        }

        /** Builds the immutable transform. */
        public Transform build() {
            return new Transform(tx, ty, tz, sx, sy, sz, lrx, lry, lrz, lrw, rrx, rry, rrz, rrw, interpolationDuration);
        }
    }

    private static float[] eulerToQuaternion(float rxDeg, float ryDeg, float rzDeg) {
        double hx = Math.toRadians(rxDeg) * 0.5;
        double hy = Math.toRadians(ryDeg) * 0.5;
        double hz = Math.toRadians(rzDeg) * 0.5;
        double cx = Math.cos(hx), sx = Math.sin(hx);
        double cy = Math.cos(hy), sy = Math.sin(hy);
        double cz = Math.cos(hz), sz = Math.sin(hz);
        return new float[]{
                (float) (sx * cy * cz + cx * sy * sz),
                (float) (cx * sy * cz - sx * cy * sz),
                (float) (cx * cy * sz - sx * sy * cz),
                (float) (cx * cy * cz + sx * sy * sz)
        };
    }
}
