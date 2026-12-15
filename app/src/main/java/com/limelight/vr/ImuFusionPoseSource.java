package com.limelight.vr;

import android.hardware.Sensor;
import android.hardware.SensorEvent;
import android.hardware.SensorEventListener;
import android.hardware.SensorManager;
import android.os.Handler;

import com.limelight.vr.fusion.OrientationFilter;

/**
 * Orientation from our own fusion (Madgwick or Mahony) over raw gyro + accel, optionally
 * with the magnetometer. A new pose is produced on every gyroscope sample, so the output
 * rate follows the gyro rate rather than the OS fusion rate.
 */
final class ImuFusionPoseSource implements PoseSource, SensorEventListener {
    private static final float GRAVITY = SensorManager.STANDARD_GRAVITY;

    private final SensorManager sensorManager;
    private final Handler handler;
    private final OrientationFilter filter;
    private final String filterName;
    private final boolean useMagnetometer;
    private final boolean sendAccel;
    private final int samplingPeriodUs;

    private Listener listener;

    private final float[] accel = new float[3];
    private final float[] mag = new float[3];
    private boolean haveAccel;
    private boolean haveMag;
    private long lastGyroTimestampNs;

    private final float[] q = new float[4];
    private final float[] gravityDir = new float[3];
    private final float[] linearAccel = new float[3];

    ImuFusionPoseSource(SensorManager sensorManager, Handler handler, OrientationFilter filter,
                        String filterName, boolean useMagnetometer, boolean sendAccel,
                        int samplingPeriodUs) {
        this.sensorManager = sensorManager;
        this.handler = handler;
        this.filter = filter;
        this.filterName = filterName;
        this.useMagnetometer = useMagnetometer;
        this.sendAccel = sendAccel;
        this.samplingPeriodUs = samplingPeriodUs;
    }

    @Override
    public boolean start(Listener listener) {
        Sensor gyro = sensorManager.getDefaultSensor(Sensor.TYPE_GYROSCOPE);
        Sensor acc = sensorManager.getDefaultSensor(Sensor.TYPE_ACCELEROMETER);
        if (gyro == null || acc == null) {
            return false;
        }
        Sensor magnetometer = null;
        if (useMagnetometer) {
            magnetometer = sensorManager.getDefaultSensor(Sensor.TYPE_MAGNETIC_FIELD);
            if (magnetometer == null) {
                return false;
            }
        }

        this.listener = listener;
        filter.reset();
        haveAccel = haveMag = false;
        lastGyroTimestampNs = 0;

        sensorManager.registerListener(this, acc, samplingPeriodUs, 0, handler);
        if (magnetometer != null) {
            // Magnetometers rarely go past 100 Hz; asking for more only wastes power.
            sensorManager.registerListener(this, magnetometer,
                    Math.max(samplingPeriodUs, 10_000), 0, handler);
        }
        sensorManager.registerListener(this, gyro, samplingPeriodUs, 0, handler);
        return true;
    }

    @Override
    public void stop() {
        sensorManager.unregisterListener(this);
        listener = null;
    }

    @Override
    public String describe() {
        return filterName + (useMagnetometer ? " gyro+accel+mag" : " gyro+accel")
                + " @ " + (1_000_000 / Math.max(1, samplingPeriodUs)) + " Hz";
    }

    @Override
    public void onSensorChanged(SensorEvent event) {
        switch (event.sensor.getType()) {
            case Sensor.TYPE_ACCELEROMETER:
                System.arraycopy(event.values, 0, accel, 0, 3);
                haveAccel = true;
                break;
            case Sensor.TYPE_MAGNETIC_FIELD:
                System.arraycopy(event.values, 0, mag, 0, 3);
                haveMag = true;
                break;
            case Sensor.TYPE_GYROSCOPE:
                onGyro(event);
                break;
            default:
                break;
        }
    }

    private void onGyro(SensorEvent event) {
        Listener l = listener;
        if (l == null) {
            return;
        }
        long ts = event.timestamp;
        if (lastGyroTimestampNs == 0 || !haveAccel) {
            lastGyroTimestampNs = ts;
            return;
        }
        double dt = (ts - lastGyroTimestampNs) * 1e-9;
        lastGyroTimestampNs = ts;

        filter.update(event.values[0], event.values[1], event.values[2],
                accel[0], accel[1], accel[2],
                useMagnetometer && haveMag, mag[0], mag[1], mag[2], dt);
        filter.getQuaternionXyzw(q);

        float[] lin = null;
        if (sendAccel) {
            filter.getGravityInDevice(gravityDir);
            linearAccel[0] = accel[0] - gravityDir[0] * GRAVITY;
            linearAccel[1] = accel[1] - gravityDir[1] * GRAVITY;
            linearAccel[2] = accel[2] - gravityDir[2] * GRAVITY;
            lin = linearAccel;
        }
        l.onPose(q, lin, ts);
    }

    @Override
    public void onAccuracyChanged(Sensor sensor, int accuracy) {}
}
