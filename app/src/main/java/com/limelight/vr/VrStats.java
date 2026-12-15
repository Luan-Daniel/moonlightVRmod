package com.limelight.vr;

/**
 * Counters for the pose stream to the bridge. Cheap enough to update on every sample; read
 * from the UI for the diagnostics screen planned in C6.
 */
public final class VrStats {
    private long posesSent;
    private long sendErrors;
    private long reconnects;
    private long lastSensorTimestampUs;
    private long maxSensorGapUs;

    private long windowStartUs;
    private long windowCount;
    private volatile float sendRateHz;

    synchronized void onPoseSent(long sensorTimestampUs) {
        posesSent++;
        if (lastSensorTimestampUs != 0) {
            long gap = sensorTimestampUs - lastSensorTimestampUs;
            if (gap > maxSensorGapUs) {
                maxSensorGapUs = gap;
            }
        }
        lastSensorTimestampUs = sensorTimestampUs;

        if (windowStartUs == 0) {
            windowStartUs = sensorTimestampUs;
        }
        windowCount++;
        long elapsed = sensorTimestampUs - windowStartUs;
        if (elapsed >= 1_000_000L) {
            sendRateHz = windowCount * 1_000_000f / elapsed;
            windowStartUs = sensorTimestampUs;
            windowCount = 0;
        }
    }

    synchronized void onSendError() {
        sendErrors++;
    }

    synchronized void onReconnect() {
        reconnects++;
    }

    public float getSendRateHz() {
        return sendRateHz;
    }

    public synchronized long getPosesSent() {
        return posesSent;
    }

    public synchronized long getSendErrors() {
        return sendErrors;
    }

    public synchronized long getReconnects() {
        return reconnects;
    }

    /** Largest gap between consecutive sensor samples sent, in microseconds. */
    public synchronized long getMaxSensorGapUs() {
        return maxSensorGapUs;
    }

    @Override
    public synchronized String toString() {
        return String.format(java.util.Locale.ROOT,
                "sent=%d rate=%.1fHz maxGap=%.1fms errors=%d reconnects=%d",
                posesSent, sendRateHz, maxSensorGapUs / 1000f, sendErrors, reconnects);
    }
}
