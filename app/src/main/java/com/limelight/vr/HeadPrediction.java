package com.limelight.vr;

/**
 * Head rotation prediction from the gyroscope, done on the phone.
 *
 * <p>The gyroscope gives the angular velocity in the device frame directly, so there is no
 * velocity to estimate by differentiating orientations (which is what made SteamVR's own
 * prediction jitter in slow turns). A short low-pass removes sensor noise without adding
 * noticeable lag.</p>
 *
 * <p>Two uses: the pose sent to the bridge is predicted by the measured pose-to-screen
 * latency, so the PC renders about where the head will be; and the timewarp predicts the
 * newest sample to the moment the warped frame lights up, so the correction is up to date.
 * Rotation vector quaternions map device to world, and gyro rates are in the device frame,
 * so a prediction is {@code q * exp(omega * t / 2)}.</p>
 */
public final class HeadPrediction {
    /** Low-pass cutoff of the gyro rate. */
    static final float GYRO_CUTOFF_HZ = 40f;
    /** A gyro rate older than this is not used (sensor paused or missing). */
    static final long MAX_GYRO_AGE_US = 50_000L;

    private final float[] omega = new float[3];
    private long omegaTimestampUs;
    private boolean haveOmega;

    /** Feeds one gyroscope sample (rad/s, device frame). */
    public synchronized void onGyro(float wx, float wy, float wz, long timestampUs) {
        if (!haveOmega || timestampUs <= omegaTimestampUs
                || timestampUs - omegaTimestampUs > MAX_GYRO_AGE_US) {
            omega[0] = wx;
            omega[1] = wy;
            omega[2] = wz;
        } else {
            float dt = (timestampUs - omegaTimestampUs) / 1e6f;
            float rc = 1f / (2f * (float) Math.PI * GYRO_CUTOFF_HZ);
            float a = dt / (rc + dt);
            omega[0] += a * (wx - omega[0]);
            omega[1] += a * (wy - omega[1]);
            omega[2] += a * (wz - omega[2]);
        }
        omegaTimestampUs = timestampUs;
        haveOmega = true;
    }

    public synchronized void reset() {
        haveOmega = false;
    }

    /**
     * Writes q predicted {@code seconds} ahead into {@code out} (may be q itself).
     *
     * @param nowUs time of the sample being predicted, to check the gyro is current
     * @return false (out = q) if there is no current gyro rate
     */
    public boolean predict(float[] q, float seconds, long nowUs, float[] out) {
        float wx, wy, wz;
        synchronized (this) {
            if (!haveOmega || Math.abs(nowUs - omegaTimestampUs) > MAX_GYRO_AGE_US) {
                if (out != q) {
                    System.arraycopy(q, 0, out, 0, 4);
                }
                return false;
            }
            wx = omega[0];
            wy = omega[1];
            wz = omega[2];
        }
        rotate(q, wx, wy, wz, seconds, out);
        return true;
    }

    /** out = q * exp(omega * t / 2), omega in the body frame. */
    static void rotate(float[] q, float wx, float wy, float wz, float t, float[] out) {
        float rate = (float) Math.sqrt(wx * wx + wy * wy + wz * wz);
        float angle = rate * t;
        float dx, dy, dz, dw;
        if (rate < 1e-6f || Math.abs(angle) < 1e-9f) {
            dx = dy = dz = 0f;
            dw = 1f;
        } else {
            float s = (float) Math.sin(angle / 2) / rate;
            dx = wx * s;
            dy = wy * s;
            dz = wz * s;
            dw = (float) Math.cos(angle / 2);
        }
        float ax = q[0], ay = q[1], az = q[2], aw = q[3];
        float rx = aw * dx + ax * dw + ay * dz - az * dy;
        float ry = aw * dy - ax * dz + ay * dw + az * dx;
        float rz = aw * dz + ax * dy - ay * dx + az * dw;
        float rw = aw * dw - ax * dx - ay * dy - az * dz;
        float n = (float) Math.sqrt(rx * rx + ry * ry + rz * rz + rw * rw);
        out[0] = rx / n;
        out[1] = ry / n;
        out[2] = rz / n;
        out[3] = rw / n;
    }
}
