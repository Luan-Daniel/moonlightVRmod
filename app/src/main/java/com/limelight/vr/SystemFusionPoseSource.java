package com.limelight.vr;

import android.hardware.Sensor;
import android.hardware.SensorEvent;
import android.hardware.SensorEventListener;
import android.hardware.SensorManager;
import android.os.Handler;

/**
 * Orientation from Android's own sensor fusion: GAME_ROTATION_VECTOR (gyro + accel, no drift
 * correction in yaw) or ROTATION_VECTOR (adds the magnetometer).
 */
final class SystemFusionPoseSource implements PoseSource, SensorEventListener {
    private final SensorManager sensorManager;
    private final Handler handler;
    private final boolean useMagnetometer;
    private final boolean sendAccel;
    private final int samplingPeriodUs;

    private Sensor rotationSensor;
    private Sensor accelSensor;
    private Listener listener;

    private final float[] q = new float[4];
    private final float[] linearAccel = new float[3];
    private boolean haveAccel;

    SystemFusionPoseSource(SensorManager sensorManager, Handler handler,
                           boolean useMagnetometer, boolean sendAccel, int samplingPeriodUs) {
        this.sensorManager = sensorManager;
        this.handler = handler;
        this.useMagnetometer = useMagnetometer;
        this.sendAccel = sendAccel;
        this.samplingPeriodUs = samplingPeriodUs;
    }

    @Override
    public boolean start(Listener listener) {
        this.listener = listener;
        rotationSensor = sensorManager.getDefaultSensor(useMagnetometer
                ? Sensor.TYPE_ROTATION_VECTOR : Sensor.TYPE_GAME_ROTATION_VECTOR);
        if (rotationSensor == null) {
            return false;
        }
        haveAccel = false;
        sensorManager.registerListener(this, rotationSensor, samplingPeriodUs, 0, handler);
        if (sendAccel) {
            accelSensor = sensorManager.getDefaultSensor(Sensor.TYPE_LINEAR_ACCELERATION);
            if (accelSensor != null) {
                sensorManager.registerListener(this, accelSensor, samplingPeriodUs, 0, handler);
            }
        }
        return true;
    }

    @Override
    public void stop() {
        sensorManager.unregisterListener(this);
        listener = null;
    }

    @Override
    public String describe() {
        return (useMagnetometer ? "ROTATION_VECTOR" : "GAME_ROTATION_VECTOR")
                + " @ " + (1_000_000 / Math.max(1, samplingPeriodUs)) + " Hz";
    }

    @Override
    public void onSensorChanged(SensorEvent event) {
        Listener l = listener;
        if (l == null) {
            return;
        }
        int type = event.sensor.getType();
        if (type == Sensor.TYPE_LINEAR_ACCELERATION) {
            linearAccel[0] = event.values[0];
            linearAccel[1] = event.values[1];
            linearAccel[2] = event.values[2];
            haveAccel = true;
            return;
        }

        float x = event.values[0], y = event.values[1], z = event.values[2];
        float w;
        if (event.values.length >= 4) {
            w = event.values[3];
        } else {
            // Before API 18 some devices omit w
            float t = 1 - x * x - y * y - z * z;
            w = t > 0 ? (float) Math.sqrt(t) : 0;
        }
        q[0] = x;
        q[1] = y;
        q[2] = z;
        q[3] = w;
        l.onPose(q, haveAccel ? linearAccel : null, event.timestamp);
    }

    @Override
    public void onAccuracyChanged(Sensor sensor, int accuracy) {}
}
