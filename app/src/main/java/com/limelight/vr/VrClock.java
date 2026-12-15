package com.limelight.vr;

/**
 * Clock shared by pose timestamps and clock sync: CLOCK_BOOTTIME in microseconds, the same
 * time base as {@code SensorEvent.timestamp} on Android. Tests can swap the source.
 */
public final class VrClock {
    public interface Source {
        long nowNanos();
    }

    private static final Source ANDROID_BOOTTIME = android.os.SystemClock::elapsedRealtimeNanos;

    private static volatile Source source = ANDROID_BOOTTIME;

    private VrClock() {}

    public static long nowUs() {
        return source.nowNanos() / 1000L;
    }

    /** For unit tests only. Pass null to restore the Android clock. */
    static void setSourceForTesting(Source s) {
        source = s != null ? s : ANDROID_BOOTTIME;
    }
}
