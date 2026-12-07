package me.stella.eidos.runtime.model;

/**
 * Immutable Display entity transformation state with interpolation duration (ticks).
 */
public record Transform(
        float tx, float ty, float tz,
        float sx, float sy, float sz,
        float lrx, float lry, float lrz, float lrw,
        float rrx, float rry, float rrz, float rrw,
        int interpolationDuration
) {

    public static final Transform IDENTITY = new Transform(
            0.0f, 0.0f, 0.0f,
            1.0f, 1.0f, 1.0f,
            0.0f, 0.0f, 0.0f, 1.0f,
            0.0f, 0.0f, 0.0f, 1.0f,
            0
    );

    public boolean hasNonDefaultTranslation() {
        return tx != 0.0f || ty != 0.0f || tz != 0.0f;
    }

    public boolean hasNonDefaultScale() {
        return sx != 1.0f || sy != 1.0f || sz != 1.0f;
    }

    public boolean hasNonDefaultLeftRotation() {
        return lrx != 0.0f || lry != 0.0f || lrz != 0.0f || lrw != 1.0f;
    }

    public boolean hasNonDefaultRightRotation() {
        return rrx != 0.0f || rry != 0.0f || rrz != 0.0f || rrw != 1.0f;
    }

    public boolean sameTranslation(Transform other) {
        return other != null && tx == other.tx && ty == other.ty && tz == other.tz;
    }

    public boolean sameScale(Transform other) {
        return other != null && sx == other.sx && sy == other.sy && sz == other.sz;
    }

    public boolean sameLeftRotation(Transform other) {
        return other != null && lrx == other.lrx && lry == other.lry && lrz == other.lrz && lrw == other.lrw;
    }

    public boolean sameRightRotation(Transform other) {
        return other != null && rrx == other.rrx && rry == other.rry && rrz == other.rrz && rrw == other.rrw;
    }

    public Transform withInterpolationDuration(int ticks) {
        int clamped = Math.max(0, ticks);
        if (clamped == this.interpolationDuration) {
            return this;
        }
        return new Transform(tx, ty, tz, sx, sy, sz, lrx, lry, lrz, lrw, rrx, rry, rrz, rrw, clamped);
    }

    public static Builder builder() {
        return new Builder();
    }

    public static final class Builder {
        private float tx, ty, tz;
        private float sx = 1.0f, sy = 1.0f, sz = 1.0f;
        private float lrx, lry, lrz, lrw = 1.0f;
        private float rrx, rry, rrz, rrw = 1.0f;
        private int interpolationDuration;

        public Builder translation(float x, float y, float z) {
            this.tx = x;
            this.ty = y;
            this.tz = z;
            return this;
        }

        public Builder scale(float x, float y, float z) {
            this.sx = x;
            this.sy = y;
            this.sz = z;
            return this;
        }

        public Builder scale(float uniform) {
            return scale(uniform, uniform, uniform);
        }

        public Builder leftRotation(float x, float y, float z, float w) {
            this.lrx = x;
            this.lry = y;
            this.lrz = z;
            this.lrw = w;
            return this;
        }

        public Builder leftRotationEulerDegrees(float rx, float ry, float rz) {
            float[] q = eulerToQuaternion(rx, ry, rz);
            return leftRotation(q[0], q[1], q[2], q[3]);
        }

        public Builder rightRotation(float x, float y, float z, float w) {
            this.rrx = x;
            this.rry = y;
            this.rrz = z;
            this.rrw = w;
            return this;
        }

        public Builder interpolationDuration(int ticks) {
            this.interpolationDuration = Math.max(0, ticks);
            return this;
        }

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
