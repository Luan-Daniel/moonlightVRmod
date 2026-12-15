package com.limelight.vr.fusion;

/**
 * Madgwick gradient-descent orientation filter (IMU and MARG variants), after
 * S. Madgwick, "An efficient orientation filter for inertial and inertial/magnetic sensor
 * arrays", 2010.
 */
public final class MadgwickFilter extends OrientationFilter {
    /** Default gain; about 0.033 suits phone-grade gyros at a few hundred Hz. */
    public static final double DEFAULT_BETA = 0.033;

    private final double beta;

    public MadgwickFilter(double beta) {
        this.beta = beta;
    }

    @Override
    protected void step(double gx, double gy, double gz,
                        double ax, double ay, double az,
                        boolean useMag, double mx, double my, double mz,
                        double dt, double gainScale) {
        double b = beta * gainScale;

        double qDot1 = 0.5 * (-q1 * gx - q2 * gy - q3 * gz);
        double qDot2 = 0.5 * (q0 * gx + q2 * gz - q3 * gy);
        double qDot3 = 0.5 * (q0 * gy - q1 * gz + q3 * gx);
        double qDot4 = 0.5 * (q0 * gz + q1 * gy - q2 * gx);

        if (!(ax == 0 && ay == 0 && az == 0)) {
            double r = invSqrt(ax * ax + ay * ay + az * az);
            ax *= r;
            ay *= r;
            az *= r;

            double s0, s1, s2, s3;
            if (useMag) {
                r = invSqrt(mx * mx + my * my + mz * mz);
                mx *= r;
                my *= r;
                mz *= r;

                double _2q0mx = 2 * q0 * mx, _2q0my = 2 * q0 * my, _2q0mz = 2 * q0 * mz;
                double _2q1mx = 2 * q1 * mx;
                double _2q0 = 2 * q0, _2q1 = 2 * q1, _2q2 = 2 * q2, _2q3 = 2 * q3;
                double _2q0q2 = 2 * q0 * q2, _2q2q3 = 2 * q2 * q3;
                double q0q0 = q0 * q0, q0q1 = q0 * q1, q0q2 = q0 * q2, q0q3 = q0 * q3;
                double q1q1 = q1 * q1, q1q2 = q1 * q2, q1q3 = q1 * q3;
                double q2q2 = q2 * q2, q2q3 = q2 * q3, q3q3 = q3 * q3;

                // Earth's field direction in the world frame
                double hx = mx * q0q0 - _2q0my * q3 + _2q0mz * q2 + mx * q1q1 + _2q1 * my * q2
                        + _2q1 * mz * q3 - mx * q2q2 - mx * q3q3;
                double hy = _2q0mx * q3 + my * q0q0 - _2q0mz * q1 + _2q1mx * q2 - my * q1q1
                        + my * q2q2 + _2q2 * mz * q3 - my * q3q3;
                double _2bx = Math.sqrt(hx * hx + hy * hy);
                double _2bz = -_2q0mx * q2 + _2q0my * q1 + mz * q0q0 + _2q1mx * q3 - mz * q1q1
                        + _2q2 * my * q3 - mz * q2q2 + mz * q3q3;
                double _4bx = 2 * _2bx, _4bz = 2 * _2bz;

                double fax = 2 * q1q3 - _2q0q2 - ax;
                double fay = 2 * q0q1 + _2q2q3 - ay;
                double faz = 1 - 2 * q1q1 - 2 * q2q2 - az;
                double fmx = _2bx * (0.5 - q2q2 - q3q3) + _2bz * (q1q3 - q0q2) - mx;
                double fmy = _2bx * (q1q2 - q0q3) + _2bz * (q0q1 + q2q3) - my;
                double fmz = _2bx * (q0q2 + q1q3) + _2bz * (0.5 - q1q1 - q2q2) - mz;

                s0 = -_2q2 * fax + _2q1 * fay - _2bz * q2 * fmx
                        + (-_2bx * q3 + _2bz * q1) * fmy + _2bx * q2 * fmz;
                s1 = _2q3 * fax + _2q0 * fay - 4 * q1 * faz + _2bz * q3 * fmx
                        + (_2bx * q2 + _2bz * q0) * fmy + (_2bx * q3 - _4bz * q1) * fmz;
                s2 = -_2q0 * fax + _2q3 * fay - 4 * q2 * faz + (-_4bx * q2 - _2bz * q0) * fmx
                        + (_2bx * q1 + _2bz * q3) * fmy + (_2bx * q0 - _4bz * q2) * fmz;
                s3 = _2q1 * fax + _2q2 * fay + (-_4bx * q3 + _2bz * q1) * fmx
                        + (-_2bx * q0 + _2bz * q2) * fmy + _2bx * q1 * fmz;
            } else {
                double _2q0 = 2 * q0, _2q1 = 2 * q1, _2q2 = 2 * q2, _2q3 = 2 * q3;
                double _4q0 = 4 * q0, _4q1 = 4 * q1, _4q2 = 4 * q2;
                double _8q1 = 8 * q1, _8q2 = 8 * q2;
                double q0q0 = q0 * q0, q1q1 = q1 * q1, q2q2 = q2 * q2, q3q3 = q3 * q3;

                s0 = _4q0 * q2q2 + _2q2 * ax + _4q0 * q1q1 - _2q1 * ay;
                s1 = _4q1 * q3q3 - _2q3 * ax + 4 * q0q0 * q1 - _2q0 * ay - _4q1 + _8q1 * q1q1
                        + _8q1 * q2q2 + _4q1 * az;
                s2 = 4 * q0q0 * q2 + _2q0 * ax + _4q2 * q3q3 - _2q3 * ay - _4q2 + _8q2 * q1q1
                        + _8q2 * q2q2 + _4q2 * az;
                s3 = 4 * q1q1 * q3 - _2q1 * ax + 4 * q2q2 * q3 - _2q2 * ay;
            }

            double sn = s0 * s0 + s1 * s1 + s2 * s2 + s3 * s3;
            if (sn > 0) {
                r = invSqrt(sn);
                qDot1 -= b * s0 * r;
                qDot2 -= b * s1 * r;
                qDot3 -= b * s2 * r;
                qDot4 -= b * s3 * r;
            }
        }

        q0 += qDot1 * dt;
        q1 += qDot2 * dt;
        q2 += qDot3 * dt;
        q3 += qDot4 * dt;
    }
}
