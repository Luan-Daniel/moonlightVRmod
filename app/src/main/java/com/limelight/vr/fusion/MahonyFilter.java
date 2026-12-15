package com.limelight.vr.fusion;

/**
 * Mahony complementary filter with proportional and integral feedback (IMU and MARG
 * variants), after R. Mahony et al., "Nonlinear Complementary Filters on the Special
 * Orthogonal Group", 2008. The integral term estimates gyro bias.
 */
public final class MahonyFilter extends OrientationFilter {
    public static final double DEFAULT_KP = 0.5;
    public static final double DEFAULT_KI = 0.01;

    private final double twoKp;
    private final double twoKi;
    private double ibx, iby, ibz;

    public MahonyFilter(double kp, double ki) {
        this.twoKp = 2 * kp;
        this.twoKi = 2 * ki;
    }

    @Override
    protected void resetState() {
        ibx = iby = ibz = 0;
    }

    @Override
    protected void step(double gx, double gy, double gz,
                        double ax, double ay, double az,
                        boolean useMag, double mx, double my, double mz,
                        double dt, double gainScale) {
        if (!(ax == 0 && ay == 0 && az == 0)) {
            double r = 1.0 / Math.sqrt(ax * ax + ay * ay + az * az);
            ax *= r;
            ay *= r;
            az *= r;

            double q0q0 = q0 * q0, q0q1 = q0 * q1, q0q2 = q0 * q2, q0q3 = q0 * q3;
            double q1q1 = q1 * q1, q1q2 = q1 * q2, q1q3 = q1 * q3;
            double q2q2 = q2 * q2, q2q3 = q2 * q3, q3q3 = q3 * q3;

            // Estimated gravity direction (half)
            double hvx = q1q3 - q0q2;
            double hvy = q0q1 + q2q3;
            double hvz = q0q0 - 0.5 + q3q3;

            double hex = ay * hvz - az * hvy;
            double hey = az * hvx - ax * hvz;
            double hez = ax * hvy - ay * hvx;

            if (useMag) {
                r = 1.0 / Math.sqrt(mx * mx + my * my + mz * mz);
                mx *= r;
                my *= r;
                mz *= r;

                double hx = 2 * (mx * (0.5 - q2q2 - q3q3) + my * (q1q2 - q0q3) + mz * (q1q3 + q0q2));
                double hy = 2 * (mx * (q1q2 + q0q3) + my * (0.5 - q1q1 - q3q3) + mz * (q2q3 - q0q1));
                double bx = Math.sqrt(hx * hx + hy * hy);
                double bz = 2 * (mx * (q1q3 - q0q2) + my * (q2q3 + q0q1) + mz * (0.5 - q1q1 - q2q2));

                double hwx = bx * (0.5 - q2q2 - q3q3) + bz * (q1q3 - q0q2);
                double hwy = bx * (q1q2 - q0q3) + bz * (q0q1 + q2q3);
                double hwz = bx * (q0q2 + q1q3) + bz * (0.5 - q1q1 - q2q2);

                hex += my * hwz - mz * hwy;
                hey += mz * hwx - mx * hwz;
                hez += mx * hwy - my * hwx;
            }

            // No integral while converging after a reset: the large initial error would wind it up
            if (twoKi > 0 && gainScale == 1.0) {
                ibx += twoKi * hex * dt;
                iby += twoKi * hey * dt;
                ibz += twoKi * hez * dt;
                gx += ibx;
                gy += iby;
                gz += ibz;
            }

            double kp = twoKp * gainScale;
            gx += kp * hex;
            gy += kp * hey;
            gz += kp * hez;
        }

        gx *= 0.5 * dt;
        gy *= 0.5 * dt;
        gz *= 0.5 * dt;
        double qa = q0, qb = q1, qc = q2;
        q0 += -qb * gx - qc * gy - q3 * gz;
        q1 += qa * gx + qc * gz - q3 * gy;
        q2 += qa * gy - qb * gz + q3 * gx;
        q3 += qa * gz + qb * gy - qc * gx;
    }
}
