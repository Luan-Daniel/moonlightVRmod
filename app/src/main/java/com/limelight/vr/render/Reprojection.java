package com.limelight.vr.render;

/**
 * Rotation-only reprojection (asynchronous timewarp) math.
 *
 * <p>The PC rendered a frame for the pose the phone sent with that frame's pose ID. By the
 * time the frame is on screen the head has turned a little more. For every direction the
 * eye looks at now, the renderer samples the frame where that direction was when it was
 * rendered: {@code d_rendered = delta * d_now}, with
 * {@code delta = M^-1 * q_rendered^-1 * q_now * M} in head coordinates.</p>
 *
 * <p>q are the raw phone rotations (device to world). Whatever the bridge does on the world
 * side (recenter, Z-up to Y-up) cancels out in the difference. M is how the phone sits in
 * the viewer, the same mount fix the bridge uses (core/src/orientation.c): head axes are
 * OpenVR/OpenGL ones, x right, y up, z towards the back of the head.</p>
 */
public final class Reprojection {
    /** How the phone sits in the viewer. */
    public enum Mount {
        /** Top of the phone on the left (Android ROTATION_90): head right = device -Y. */
        LANDSCAPE_LEFT,
        /** Top of the phone on the right (ROTATION_270): head right = device +Y. */
        LANDSCAPE_RIGHT,
        PORTRAIT;

        /** @param rotation {@code Display.getRotation()} (Surface.ROTATION_*) */
        public static Mount fromDisplayRotation(int rotation) {
            switch (rotation) {
                case 1: // Surface.ROTATION_90
                    return LANDSCAPE_LEFT;
                case 3: // Surface.ROTATION_270
                    return LANDSCAPE_RIGHT;
                default:
                    return PORTRAIT;
            }
        }
    }

    /** Above this the frame is too far off to warp usefully (or the pose lookup is wrong). */
    public static final float MAX_ANGLE_RAD = (float) Math.toRadians(30);

    private static final float SQRT_HALF = (float) Math.sqrt(0.5);

    private Reprojection() {}

    /**
     * Writes delta as a column-major 3x3 matrix (ready for glUniformMatrix3fv).
     *
     * @param qRendered pose the frame was rendered with, x y z w
     * @param qNow      current pose, x y z w
     * @return the rotation angle of delta in radians
     */
    public static float delta(float[] qRendered, float[] qNow, Mount mount, float[] outMat3) {
        return delta(qRendered, null, qNow, mount, outMat3);
    }

    /**
     * Same, when SteamVR predicted the pose: the frame was rendered at
     * {@code head(qRendered) * frameDelta} (bridge FRAME_POSE, head axes), so the warp is
     * {@code frameDelta^-1 * M^-1 * q_rendered^-1 * q_now * M}.
     *
     * @param frameDelta x y z w, or null for none (identity)
     */
    public static float delta(float[] qRendered, float[] frameDelta, float[] qNow, Mount mount,
                              float[] outMat3) {
        // d = q_rendered^-1 * q_now (unit quaternions: the inverse is the conjugate)
        float[] d = mul(conj(normalize(qRendered)), normalize(qNow));
        float[] m = mountQuat(mount);
        float[] h = mul(mul(conj(m), d), m);
        if (frameDelta != null) {
            h = mul(conj(normalize(frameDelta)), h);
        }
        toMat3(h, outMat3);
        float w = Math.min(1f, Math.abs(h[3]));
        return 2f * (float) Math.acos(w);
    }

    /** Identity, for frames without a usable pose. */
    public static void identity(float[] outMat3) {
        for (int i = 0; i < 9; i++) {
            outMat3[i] = (i % 4 == 0) ? 1f : 0f;
        }
    }

    /** Head axes in device coordinates as a rotation, x y z w (bridge's mount_fix). */
    static float[] mountQuat(Mount mount) {
        switch (mount) {
            case LANDSCAPE_LEFT: // -90 degrees about Z
                return new float[]{0f, 0f, -SQRT_HALF, SQRT_HALF};
            case LANDSCAPE_RIGHT: // +90 degrees about Z
                return new float[]{0f, 0f, SQRT_HALF, SQRT_HALF};
            case PORTRAIT:
            default:
                return new float[]{0f, 0f, 0f, 1f};
        }
    }

    static float[] mul(float[] a, float[] b) {
        return new float[]{
                a[3] * b[0] + a[0] * b[3] + a[1] * b[2] - a[2] * b[1],
                a[3] * b[1] - a[0] * b[2] + a[1] * b[3] + a[2] * b[0],
                a[3] * b[2] + a[0] * b[1] - a[1] * b[0] + a[2] * b[3],
                a[3] * b[3] - a[0] * b[0] - a[1] * b[1] - a[2] * b[2]};
    }

    static float[] conj(float[] q) {
        return new float[]{-q[0], -q[1], -q[2], q[3]};
    }

    static float[] normalize(float[] q) {
        float n = (float) Math.sqrt(q[0] * q[0] + q[1] * q[1] + q[2] * q[2] + q[3] * q[3]);
        if (n < 1e-6f) {
            return new float[]{0f, 0f, 0f, 1f};
        }
        return new float[]{q[0] / n, q[1] / n, q[2] / n, q[3] / n};
    }

    /** Rotation matrix of unit quaternion q, column-major. */
    static void toMat3(float[] q, float[] out) {
        float x = q[0], y = q[1], z = q[2], w = q[3];
        // column 0
        out[0] = 1 - 2 * (y * y + z * z);
        out[1] = 2 * (x * y + z * w);
        out[2] = 2 * (x * z - y * w);
        // column 1
        out[3] = 2 * (x * y - z * w);
        out[4] = 1 - 2 * (x * x + z * z);
        out[5] = 2 * (y * z + x * w);
        // column 2
        out[6] = 2 * (x * z + y * w);
        out[7] = 2 * (y * z - x * w);
        out[8] = 1 - 2 * (x * x + y * y);
    }

    /** m * v for a column-major 3x3 m. For tests and the CPU side. */
    static float[] apply(float[] m, float[] v) {
        return new float[]{
                m[0] * v[0] + m[3] * v[1] + m[6] * v[2],
                m[1] * v[0] + m[4] * v[1] + m[7] * v[2],
                m[2] * v[0] + m[5] * v[1] + m[8] * v[2]};
    }
}
