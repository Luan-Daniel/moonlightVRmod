package com.limelight.vr.render;

import java.util.Locale;

/**
 * What the renderer learns from each frame's pose mark, summed over one-second windows.
 * Updated on the render thread; {@link #summary()} can be read from any thread (it is the
 * last finished window, for the performance overlay and the log).
 */
public final class VrFrameStats {
    private static final long WINDOW_US = 1_000_000L;

    private long windowStartUs;
    private int frames;
    private int marksRead;
    private int badCrc;
    private int unknownIds;
    private int repeats;
    private int stale;
    private int framePoseMissing;
    private int warped;
    private long latencySumUs;
    private long latencyMaxUs;
    private int latencyCount;
    private float warpSumDeg;
    private long lastPoseId = -1;

    private volatile String summary = "";
    private volatile float markReadPercent;
    private volatile float meanLatencyMs;

    /** One drawn frame. */
    void onFrame(long nowUs, PoseMark.Result mark, boolean poseFound, long latencyUs,
                 boolean didWarp, float warpDeg, boolean staleMark, boolean noFramePose) {
        if (staleMark) {
            stale++;
        }
        if (noFramePose) {
            framePoseMissing++;
        }
        if (windowStartUs == 0) {
            windowStartUs = nowUs;
        }
        frames++;
        if (mark != null) {
            if (mark.status == PoseMark.Status.OK) {
                marksRead++;
                if (mark.poseId == lastPoseId) {
                    repeats++;
                }
                lastPoseId = mark.poseId;
                if (!poseFound && !staleMark) {
                    unknownIds++;
                }
            } else if (mark.status == PoseMark.Status.BAD_CRC) {
                badCrc++;
            }
        }
        if (poseFound) {
            latencySumUs += latencyUs;
            latencyCount++;
            latencyMaxUs = Math.max(latencyMaxUs, latencyUs);
        }
        if (didWarp) {
            warped++;
            warpSumDeg += warpDeg;
        }

        if (nowUs - windowStartUs >= WINDOW_US) {
            finishWindow();
            windowStartUs = nowUs;
        }
    }

    private void finishWindow() {
        markReadPercent = frames > 0 ? 100f * marksRead / frames : 0f;
        meanLatencyMs = latencyCount > 0 ? latencySumUs / 1000f / latencyCount : 0f;
        StringBuilder sb = new StringBuilder();
        sb.append(String.format(Locale.ROOT, "VR: pose mark %.0f%%", markReadPercent));
        if (latencyCount > 0) {
            sb.append(String.format(Locale.ROOT, ", pose to screen %.1f ms (max %.1f)",
                    meanLatencyMs, latencyMaxUs / 1000f));
        }
        if (warped > 0) {
            sb.append(String.format(Locale.ROOT, ", timewarp %.2f\u00b0", warpSumDeg / warped));
        }
        if (repeats > 0 || stale > 0 || badCrc > 0 || unknownIds > 0 || framePoseMissing > 0) {
            sb.append(String.format(Locale.ROOT,
                    " [repeat %d, stale %d, crc %d, unknown %d, no FRAME_POSE %d]",
                    repeats, stale, badCrc, unknownIds, framePoseMissing));
        }
        summary = sb.toString();

        frames = marksRead = badCrc = unknownIds = repeats = warped = latencyCount = 0;
        stale = framePoseMissing = 0;
        latencySumUs = latencyMaxUs = 0;
        warpSumDeg = 0f;
    }

    /** Last one-second window as one line, empty before the first second. */
    public String summary() {
        return summary;
    }

    public float getMarkReadPercent() {
        return markReadPercent;
    }

    public float getMeanLatencyMs() {
        return meanLatencyMs;
    }
}
