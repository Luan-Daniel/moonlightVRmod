package com.limelight.vr.fusion;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class OrientationFilterTest {
    private static final double G = 9.81;
    // Earth field in Android's world frame (x east, y north, z up), µT, pointing down-north
    private static final double[] MAG_ENU = {0, 20, -40};

    /** Rotation matrix (device -> world) of quaternion {x, y, z, w}. */
    private static double[][] matrix(double x, double y, double z, double w) {
        return new double[][]{
                {1 - 2 * (y * y + z * z), 2 * (x * y - z * w), 2 * (x * z + y * w)},
                {2 * (x * y + z * w), 1 - 2 * (x * x + z * z), 2 * (y * z - x * w)},
                {2 * (x * z - y * w), 2 * (y * z + x * w), 1 - 2 * (x * x + y * y)},
        };
    }

    /** world -> device: R^T v */
    private static double[] toDevice(double[][] r, double[] v) {
        return new double[]{
                r[0][0] * v[0] + r[1][0] * v[1] + r[2][0] * v[2],
                r[0][1] * v[0] + r[1][1] * v[1] + r[2][1] * v[2],
                r[0][2] * v[0] + r[1][2] * v[1] + r[2][2] * v[2],
        };
    }

    private static double[] axisAngle(double ax, double ay, double az, double angle) {
        double n = Math.sqrt(ax * ax + ay * ay + az * az);
        double s = Math.sin(angle / 2) / n;
        return new double[]{ax * s, ay * s, az * s, Math.cos(angle / 2)};
    }

    /** Angle between two orientations, radians. */
    private static double angleBetween(double[] a, float[] b) {
        double dot = Math.abs(a[0] * b[0] + a[1] * b[1] + a[2] * b[2] + a[3] * b[3]);
        return 2 * Math.acos(Math.min(1, dot));
    }

    private static void runStationary(OrientationFilter f, double[] qTrue, boolean useMag, double seconds) {
        double[][] r = matrix(qTrue[0], qTrue[1], qTrue[2], qTrue[3]);
        double[] acc = toDevice(r, new double[]{0, 0, G});
        double[] mag = toDevice(r, MAG_ENU);
        double dt = 0.005;
        for (int i = 0; i < seconds / dt; i++) {
            f.update(0, 0, 0, acc[0], acc[1], acc[2], useMag, mag[0], mag[1], mag[2], dt);
        }
    }

    private static void assertConvergesWithMag(OrientationFilter f) {
        double[] qTrue = axisAngle(0.3, -0.5, 0.8, 1.2);
        runStationary(f, qTrue, true, 5);
        float[] q = new float[4];
        f.getQuaternionXyzw(q);
        double err = Math.toDegrees(angleBetween(qTrue, q));
        assertTrue("orientation error " + err + " deg", err < 1.0);
    }

    private static void assertTiltConvergesWithoutMag(OrientationFilter f) {
        double[] qTrue = axisAngle(1, 0.4, 0, 0.7);
        runStationary(f, qTrue, false, 5);
        float[] g = new float[3];
        f.getGravityInDevice(g);
        double[] expected = toDevice(matrix(qTrue[0], qTrue[1], qTrue[2], qTrue[3]), new double[]{0, 0, 1});
        double dot = g[0] * expected[0] + g[1] * expected[1] + g[2] * expected[2];
        double err = Math.toDegrees(Math.acos(Math.min(1, dot)));
        assertTrue("tilt error " + err + " deg", err < 1.0);
    }

    private static void assertTracksYawRotation(OrientationFilter f) {
        // Flat on a table, z up, spinning about z at 1 rad/s for 1 s
        double dt = 0.0025;
        for (int i = 0; i < 400; i++) {
            f.update(0, 0, 0, 0, 0, G, false, 0, 0, 0, dt);
        }
        float[] q0 = new float[4];
        f.getQuaternionXyzw(q0);
        for (int i = 0; i < 400; i++) {
            f.update(0, 0, 1.0, 0, 0, G, false, 0, 0, 0, dt);
        }
        float[] q1 = new float[4];
        f.getQuaternionXyzw(q1);
        double turned = angleBetween(new double[]{q0[0], q0[1], q0[2], q0[3]}, q1);
        assertEquals(1.0, turned, 0.02);
    }

    /** Aligned flat, then the accelerometer says 30 degrees of tilt with no gyro motion. */
    private static void assertRecoversTilt(OrientationFilter f) {
        runStationary(f, new double[]{0, 0, 0, 1}, false, 2);
        double[] qTrue = axisAngle(1, 0, 0, Math.toRadians(30));
        runStationary(f, qTrue, false, 30);
        float[] g = new float[3];
        f.getGravityInDevice(g);
        double[] expected = toDevice(matrix(qTrue[0], qTrue[1], qTrue[2], qTrue[3]), new double[]{0, 0, 1});
        double dot = g[0] * expected[0] + g[1] * expected[1] + g[2] * expected[2];
        double err = Math.toDegrees(Math.acos(Math.min(1, dot)));
        assertTrue("tilt error " + err + " deg", err < 1.0);
    }

    @Test
    public void madgwickRecoversFromTiltError() {
        assertRecoversTilt(new MadgwickFilter(MadgwickFilter.DEFAULT_BETA));
    }

    @Test
    public void mahonyRecoversFromTiltError() {
        assertRecoversTilt(new MahonyFilter(MahonyFilter.DEFAULT_KP, MahonyFilter.DEFAULT_KI));
    }

    @Test
    public void flatDeviceStartsAtAndroidIdentity() {
        OrientationFilter f = new MadgwickFilter(MadgwickFilter.DEFAULT_BETA);
        f.update(0, 0, 0, 0, 0, G, false, 0, 0, 0, 0.005);
        float[] q = new float[4];
        f.getQuaternionXyzw(q);
        assertEquals(1.0, Math.abs(q[3]), 1e-6);
    }

    @Test
    public void madgwickMargConvergesToTrueOrientation() {
        assertConvergesWithMag(new MadgwickFilter(MadgwickFilter.DEFAULT_BETA));
    }

    @Test
    public void mahonyMargConvergesToTrueOrientation() {
        assertConvergesWithMag(new MahonyFilter(MahonyFilter.DEFAULT_KP, MahonyFilter.DEFAULT_KI));
    }

    @Test
    public void madgwickImuFindsTilt() {
        assertTiltConvergesWithoutMag(new MadgwickFilter(MadgwickFilter.DEFAULT_BETA));
    }

    @Test
    public void mahonyImuFindsTilt() {
        assertTiltConvergesWithoutMag(new MahonyFilter(MahonyFilter.DEFAULT_KP, MahonyFilter.DEFAULT_KI));
    }

    @Test
    public void madgwickIntegratesGyro() {
        assertTracksYawRotation(new MadgwickFilter(MadgwickFilter.DEFAULT_BETA));
    }

    @Test
    public void mahonyIntegratesGyro() {
        assertTracksYawRotation(new MahonyFilter(MahonyFilter.DEFAULT_KP, 0));
    }

    @Test
    public void ignoresBadTimeSteps() {
        OrientationFilter f = new MadgwickFilter(MadgwickFilter.DEFAULT_BETA);
        f.update(5, 5, 5, 0, 0, G, false, 0, 0, 0, -1);
        f.update(5, 5, 5, 0, 0, G, false, 0, 0, 0, 2);
        f.update(5, 5, 5, 0, 0, G, false, 0, 0, 0, Double.NaN);
        float[] q = new float[4];
        f.getQuaternionXyzw(q);
        // Identity in the filter frame is a 90 degree yaw in Android's frame
        assertEquals(0, q[0], 1e-6);
        assertEquals(0, q[1], 1e-6);
        assertEquals(Math.sqrt(0.5), q[2], 1e-6);
        assertEquals(Math.sqrt(0.5), q[3], 1e-6);
    }
}
