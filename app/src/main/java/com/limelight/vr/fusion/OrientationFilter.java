package com.limelight.vr.fusion;

/**
 * Sensor fusion filter that turns gyroscope, accelerometer and (optionally) magnetometer
 * samples into an orientation.
 *
 * <p>Inputs are in the Android device frame: gyro in rad/s, accel in m/s^2 (any unit works,
 * it is normalized), mag in µT (normalized too). The output quaternion rotates device
 * coordinates into world coordinates, the same convention as Android's rotation vector.
 * The world frame of the filters is x = magnetic north, z = up; {@link #getQuaternionXyzw}
 * converts it to Android's x = east, y = north, z = up.</p>
 */
public abstract class OrientationFilter {
    // q = w + xi + yj + zk, filter world frame (x north)
    protected double q0 = 1, q1 = 0, q2 = 0, q3 = 0;

    // rotation of +90 degrees about z: filter world (x north) -> Android world (y north)
    private static final double HALF_SQRT2 = Math.sqrt(0.5);

    /** Gain multiplier used while converging after a reset. */
    private static final double WARMUP_GAIN = 10.0;
    private static final double WARMUP_SECONDS = 1.0;
    private double warmupRemainingS = WARMUP_SECONDS;
    private boolean aligned;

    /** Back to identity, with a short high-gain phase to converge fast. */
    public final void reset() {
        q0 = 1;
        q1 = q2 = q3 = 0;
        warmupRemainingS = WARMUP_SECONDS;
        aligned = false;
        resetState();
    }

    protected void resetState() {}

    /**
     * Advances the filter by {@code dt} seconds.
     *
     * @param useMag whether {@code m*} holds a valid magnetometer sample
     */
    public final void update(double gx, double gy, double gz,
                             double ax, double ay, double az,
                             boolean useMag, double mx, double my, double mz,
                             double dt) {
        if (!(dt > 0) || dt > 0.5) {
            // Bad or huge gap (sensor paused): skip integration, keep the estimate.
            return;
        }
        double gainScale = 1.0;
        if (warmupRemainingS > 0) {
            gainScale = WARMUP_GAIN;
            warmupRemainingS -= dt;
        }
        boolean magOk = useMag && !(mx == 0 && my == 0 && mz == 0);
        if (!aligned) {
            aligned = align(ax, ay, az, magOk, mx, my, mz);
            if (aligned) {
                return;
            }
        }
        step(gx, gy, gz, ax, ay, az, magOk, mx, my, mz, dt, gainScale);
        normalize();
    }

    protected abstract void step(double gx, double gy, double gz,
                                 double ax, double ay, double az,
                                 boolean useMag, double mx, double my, double mz,
                                 double dt, double gainScale);

    /**
     * Starts from the orientation measured by the accelerometer (tilt) and the magnetometer
     * (heading). Without a magnetometer, the device's y axis sets the initial heading.
     * Starting close to the truth avoids a long convergence and integral wind-up.
     */
    private boolean align(double ax, double ay, double az,
                          boolean useMag, double mx, double my, double mz) {
        double an = Math.sqrt(ax * ax + ay * ay + az * az);
        if (an == 0) {
            return false;
        }
        double ux = ax / an, uy = ay / an, uz = az / an;

        double rx = 0, ry = 1, rz = 0;
        if (useMag) {
            rx = mx;
            ry = my;
            rz = mz;
        }
        // east = ref x up
        double ex = ry * uz - rz * uy;
        double ey = rz * ux - rx * uz;
        double ez = rx * uy - ry * ux;
        double en = Math.sqrt(ex * ex + ey * ey + ez * ez);
        if (en < 1e-3) {
            if (useMag) {
                return false; // field parallel to gravity, wait for a better sample
            }
            // device y is vertical: use device x as the reference instead
            ex = 0;
            ey = uz;
            ez = -uy;
            en = Math.sqrt(ey * ey + ez * ez);
        }
        ex /= en;
        ey /= en;
        ez /= en;
        // north = up x east
        double nx = uy * ez - uz * ey;
        double ny = uz * ex - ux * ez;
        double nz = ux * ey - uy * ex;

        // Rows of the device->world matrix in the filter frame (x north, y west, z up)
        setFromMatrix(nx, ny, nz, -ex, -ey, -ez, ux, uy, uz);
        normalize();
        return true;
    }

    private void setFromMatrix(double m00, double m01, double m02,
                               double m10, double m11, double m12,
                               double m20, double m21, double m22) {
        double trace = m00 + m11 + m22;
        if (trace > 0) {
            double s = 0.5 / Math.sqrt(trace + 1);
            q0 = 0.25 / s;
            q1 = (m21 - m12) * s;
            q2 = (m02 - m20) * s;
            q3 = (m10 - m01) * s;
        } else if (m00 > m11 && m00 > m22) {
            double s = 2 * Math.sqrt(1 + m00 - m11 - m22);
            q0 = (m21 - m12) / s;
            q1 = 0.25 * s;
            q2 = (m01 + m10) / s;
            q3 = (m02 + m20) / s;
        } else if (m11 > m22) {
            double s = 2 * Math.sqrt(1 + m11 - m00 - m22);
            q0 = (m02 - m20) / s;
            q1 = (m01 + m10) / s;
            q2 = 0.25 * s;
            q3 = (m12 + m21) / s;
        } else {
            double s = 2 * Math.sqrt(1 + m22 - m00 - m11);
            q0 = (m10 - m01) / s;
            q1 = (m02 + m20) / s;
            q2 = (m12 + m21) / s;
            q3 = 0.25 * s;
        }
    }

    private void normalize() {
        double n = Math.sqrt(q0 * q0 + q1 * q1 + q2 * q2 + q3 * q3);
        if (n == 0 || Double.isNaN(n)) {
            q0 = 1;
            q1 = q2 = q3 = 0;
            return;
        }
        q0 /= n;
        q1 /= n;
        q2 /= n;
        q3 /= n;
    }

    /**
     * Orientation in Android's world frame (x east, y north, z up), in rotation vector
     * order {x, y, z, w}.
     */
    public final void getQuaternionXyzw(float[] out) {
        // r = (cos45, 0, 0, sin45) ⊗ q
        double rw = HALF_SQRT2 * (q0 - q3);
        double rx = HALF_SQRT2 * (q1 - q2);
        double ry = HALF_SQRT2 * (q2 + q1);
        double rz = HALF_SQRT2 * (q3 + q0);
        out[0] = (float) rx;
        out[1] = (float) ry;
        out[2] = (float) rz;
        out[3] = (float) rw;
    }

    /**
     * Gravity direction in the device frame (unit vector), from the current estimate.
     * Used to remove gravity from the accelerometer.
     */
    public final void getGravityInDevice(float[] out) {
        out[0] = (float) (2 * (q1 * q3 - q0 * q2));
        out[1] = (float) (2 * (q0 * q1 + q2 * q3));
        out[2] = (float) (q0 * q0 - q1 * q1 - q2 * q2 + q3 * q3);
    }

    protected static double invSqrt(double x) {
        return 1.0 / Math.sqrt(x);
    }
}
