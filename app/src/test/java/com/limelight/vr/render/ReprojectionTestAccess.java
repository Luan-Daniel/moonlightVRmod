package com.limelight.vr.render;

/** Gives tests in other packages the quaternion product. */
public final class ReprojectionTestAccess {
    private ReprojectionTestAccess() {}

    public static float[] mul(float[] a, float[] b) {
        return Reprojection.mul(a, b);
    }
}
