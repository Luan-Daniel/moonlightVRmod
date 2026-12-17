package com.limelight.vr;

import android.content.Context;
import android.hardware.SensorManager;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.Process;

import com.limelight.BuildConfig;
import com.limelight.LimeLog;
import com.limelight.vr.fusion.MadgwickFilter;
import com.limelight.vr.fusion.MahonyFilter;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * VR mode for one stream: reads the head pose from the phone's sensors and sends it to the
 * sunshineVRbridge on the streaming PC (and to any extra SlimeVR-compatible destinations).
 *
 * <p>Lifecycle, driven by Game: {@link #start} when the stream connects, {@link #pause} /
 * {@link #resume} around picture-in-picture, {@link #stop} when the stream ends.</p>
 */
public final class VrSession implements PoseSource.Listener, VrProtocol.BridgeExtensionHandler,
        android.hardware.SensorEventListener {
    /** Prediction horizon before the renderer has measured the latency. */
    static final long DEFAULT_PREDICTION_US = 40_000L;

    /** Told when the bridge reports a new RENDER_INFO. Called on a network thread. */
    public interface RenderInfoListener {
        void onRenderInfo(VrProtocol.RenderInfo info);
    }

    private final Context context;
    private final VrSettings settings;
    private final String pcHost;
    private final VrStats stats = new VrStats();
    private final PoseHistory poseHistory = new PoseHistory();
    private final List<VrDestination> destinations = new CopyOnWriteArrayList<>();

    private HandlerThread sensorThread;
    private Handler sensorHandler;
    private PoseSource source;
    private boolean started;
    private boolean paused;
    private volatile VrProtocol.DisplayInfo displayInfo;
    private volatile VrProtocol.RenderInfo renderInfo;
    private final float[] predicted = new float[4];
    private SensorManager gyroManager;
    private volatile RenderInfoListener renderInfoListener;

    public VrSession(Context context, VrSettings settings, String pcHost) {
        this.context = context.getApplicationContext();
        this.settings = settings;
        this.pcHost = pcHost;
    }

    public VrSettings getSettings() {
        return settings;
    }

    public VrStats getStats() {
        return stats;
    }

    /** Poses sent to the bridge by pose ID, for the renderer's pose mark lookup. */
    public PoseHistory getPoseHistory() {
        return poseHistory;
    }

    /** @return false if this phone lacks the sensors for the chosen fusion mode */
    public synchronized boolean start() {
        if (started) {
            return true;
        }

        byte[] mac = VrSettings.deviceMac(context);
        String version = BuildConfig.VERSION_NAME;
        destinations.add(new VrDestination(stripBrackets(pcHost), settings.bridgePort, true, version, mac, stats));
        for (VrSettings.Endpoint e : settings.extraDestinations) {
            destinations.add(new VrDestination(e.host, e.port, false, version, mac, stats));
        }
        for (VrDestination d : destinations) {
            d.setDisplayInfo(displayInfo);
            d.setExtensionHandler(this);
            d.start();
        }

        sensorThread = new HandlerThread("VR-Sensors", Process.THREAD_PRIORITY_URGENT_DISPLAY);
        sensorThread.start();
        sensorHandler = new Handler(sensorThread.getLooper());
        source = createSource(sensorHandler);
        started = true;
        paused = false;

        if (!source.start(this)) {
            LimeLog.severe("VR: sensors missing for " + source.describe());
            stop();
            return false;
        }
        startGyro();
        LimeLog.info("VR: pose source " + source.describe() + ", " + destinations.size() + " destination(s)");
        return true;
    }

    public synchronized void stop() {
        if (!started) {
            return;
        }
        started = false;
        if (source != null) {
            source.stop();
            source = null;
        }
        stopGyro();
        if (sensorThread != null) {
            sensorThread.quitSafely();
            sensorThread = null;
        }
        sensorHandler = null;
        for (VrDestination d : destinations) {
            d.stop();
        }
        destinations.clear();
        LimeLog.info("VR: stopped, " + stats);
    }

    /** Stops the sensors (e.g. in picture-in-picture) but keeps the connections. */
    public synchronized void pause() {
        if (started && !paused && source != null) {
            source.stop();
            stopGyro();
            paused = true;
        }
    }

    public synchronized void resume() {
        if (started && paused && source != null) {
            paused = !source.start(this);
            if (!paused) {
                startGyro();
            }
        }
    }

    /** What the phone shows (protocol v1), forwarded to the bridge. May be called before start. */
    public void setDisplayInfo(VrProtocol.DisplayInfo info) {
        displayInfo = info;
        for (VrDestination d : destinations) {
            d.setDisplayInfo(info);
        }
        if (info != null) {
            LimeLog.info("VR: display info " + info);
        }
    }

    /** Gets every new RENDER_INFO, and the current one right away if there is one. */
    public void setRenderInfoListener(RenderInfoListener listener) {
        renderInfoListener = listener;
        VrProtocol.RenderInfo info = renderInfo;
        if (listener != null && info != null) {
            listener.onRenderInfo(info);
        }
    }

    @Override
    public void onRenderInfo(VrProtocol.RenderInfo info) {
        if (info.equals(renderInfo)) {
            return;
        }
        renderInfo = info;
        LimeLog.info("VR: render info " + info);
        RenderInfoListener l = renderInfoListener;
        if (l != null) {
            l.onRenderInfo(info);
        }
    }

    @Override
    public void onFramePose(VrProtocol.FramePose pose) {
        poseHistory.setFrameDelta(pose.poseId, pose.frameIndex, pose.delta);
        poseHistory.addFramePose(pose.frameIndex, pose.poseId, pose.delta);
    }

    /**
     * Recenter: yaw only, or a full reset (yaw + tilt reference).
     *
     * <p>Called from the UI thread (volume keys). Sending a datagram there throws
     * NetworkOnMainThreadException and kills the app, so the send runs on the sensor thread,
     * which already does all the other pose sends.</p>
     */
    public synchronized void recenter(boolean full) {
        final int action = full ? VrProtocol.USER_ACTION_RESET_FULL : VrProtocol.USER_ACTION_RESET_YAW;
        Handler h = sensorHandler;
        if (!started || h == null) {
            return;
        }
        h.post(() -> {
            for (VrDestination d : destinations) {
                d.sendUserAction(action);
            }
        });
        LimeLog.info("VR: recenter requested (" + (full ? "full" : "yaw") + ")");
    }

    @Override
    public void onPose(float[] qXyzw, float[] linearAccel, long timestampNs) {
        long tsUs = timestampNs / 1000L;
        // The bridge gets the rotation predicted to when this sample's frame will light up
        // on the phone, so the PC renders about where the head will be and the timewarp
        // only corrects the prediction error. Extra destinations (body trackers) get the
        // sensor's own rotation.
        float[] toBridge = qXyzw;
        if (settings.prediction) {
            long horizonUs = poseHistory.getTargetLatencyUs();
            if (horizonUs <= 0) {
                horizonUs = DEFAULT_PREDICTION_US;
            }
            horizonUs = Math.min(horizonUs, settings.predictionMaxMs * 1000L);
            if (poseHistory.prediction().predict(qXyzw, horizonUs / 1e6f, tsUs, predicted)) {
                toBridge = predicted;
            }
        }
        // Sensor thread. The copy-on-write list makes this safe against a concurrent stop().
        for (VrDestination d : destinations) {
            long poseId = d.sendPose(d.isBridge() ? toBridge : qXyzw, linearAccel, tsUs);
            if (poseId != 0 && d.isBridge()) {
                poseHistory.add(poseId, toBridge, qXyzw, tsUs);
            }
        }
    }

    /** Gyroscope for the prediction, on the sensor thread, whatever the fusion mode. */
    private void startGyro() {
        if (!settings.prediction || sensorHandler == null) {
            return;
        }
        SensorManager sm = (SensorManager) context.getSystemService(Context.SENSOR_SERVICE);
        android.hardware.Sensor gyro = sm.getDefaultSensor(android.hardware.Sensor.TYPE_GYROSCOPE);
        if (gyro == null) {
            LimeLog.warning("VR: no gyroscope, prediction off");
            return;
        }
        int periodUs = settings.sensorRateHz > 0 ? 1_000_000 / settings.sensorRateHz : 0;
        poseHistory.prediction().reset();
        sm.registerListener(this, gyro, periodUs, 0, sensorHandler);
        gyroManager = sm;
    }

    private void stopGyro() {
        if (gyroManager != null) {
            gyroManager.unregisterListener(this);
            gyroManager = null;
        }
    }

    @Override
    public void onSensorChanged(android.hardware.SensorEvent event) {
        poseHistory.prediction().onGyro(event.values[0], event.values[1], event.values[2],
                event.timestamp / 1000L);
    }

    @Override
    public void onAccuracyChanged(android.hardware.Sensor sensor, int accuracy) {}

    private PoseSource createSource(Handler handler) {
        SensorManager sm = (SensorManager) context.getSystemService(Context.SENSOR_SERVICE);
        int periodUs = settings.sensorRateHz > 0 ? 1_000_000 / settings.sensorRateHz : 0;
        switch (settings.fusionMode) {
            case SYSTEM_MAG:
                return new SystemFusionPoseSource(sm, handler, true, settings.sendAccel, periodUs);
            case MADGWICK_IMU:
                return new ImuFusionPoseSource(sm, handler, new MadgwickFilter(MadgwickFilter.DEFAULT_BETA),
                        "Madgwick", false, settings.sendAccel, periodUs);
            case MADGWICK_MARG:
                return new ImuFusionPoseSource(sm, handler, new MadgwickFilter(MadgwickFilter.DEFAULT_BETA),
                        "Madgwick", true, settings.sendAccel, periodUs);
            case MAHONY_IMU:
                return new ImuFusionPoseSource(sm, handler,
                        new MahonyFilter(MahonyFilter.DEFAULT_KP, MahonyFilter.DEFAULT_KI),
                        "Mahony", false, settings.sendAccel, periodUs);
            case MAHONY_MARG:
                return new ImuFusionPoseSource(sm, handler,
                        new MahonyFilter(MahonyFilter.DEFAULT_KP, MahonyFilter.DEFAULT_KI),
                        "Mahony", true, settings.sendAccel, periodUs);
            case SYSTEM_GAME:
            default:
                return new SystemFusionPoseSource(sm, handler, false, settings.sendAccel, periodUs);
        }
    }

    private static String stripBrackets(String host) {
        if (host != null && host.startsWith("[") && host.endsWith("]")) {
            return host.substring(1, host.length() - 1);
        }
        return host;
    }
}
