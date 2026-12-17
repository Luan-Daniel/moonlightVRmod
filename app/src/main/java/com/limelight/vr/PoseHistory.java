package com.limelight.vr;

/**
 * The last poses sent to the bridge, by pose ID (the bundle's packet number, see the
 * bridge's docs/protocol.md). The renderer reads the pose ID from each frame's pose mark and
 * looks up here which orientation the PC rendered that frame with and when it was sensed.
 *
 * <p>Written by the sensor thread, read by the render thread. Rotations are the raw phone
 * rotation (device to world, Android rotation vector frame), before any recenter or axis
 * change done by the bridge.</p>
 */
public final class PoseHistory {
    /** About 1 s of poses at 500 Hz: more than the PC ever lags behind. */
    public static final int CAPACITY = 512;

    private final long[] ids = new long[CAPACITY];
    private final float[] quats = new float[CAPACITY * 4];
    private final long[] sensorTsUs = new long[CAPACITY];
    private final float[] rawQuats = new float[CAPACITY * 4];
    private final HeadPrediction prediction = new HeadPrediction();
    /** Sample to photon latency measured by the renderer, us; 0 = not measured yet. */
    private volatile long targetLatencyUs;
    // FRAME_POSE deltas per pose and driver frame parity: with SteamVR prediction several
    // consecutive frames can carry the same pose ID, each with its own delta
    private final float[] frameDeltas = new float[CAPACITY * 2 * 4];
    private final boolean[] hasFrameDelta = new boolean[CAPACITY * 2];
    private final int[] latestParity = new int[CAPACITY];
    private int next;
    private int count;

    /** One pose, copied out so the caller does not hold the lock. */
    public static final class Entry {
        public long poseId;
        /** x, y, z, w: the rotation sent to the bridge (predicted when prediction is on) */
        public final float[] q = new float[4];
        /** x, y, z, w: the sensor's own rotation at sensorTimestampUs */
        public final float[] raw = new float[4];
        public long sensorTimestampUs;
        /**
         * From the bridge's FRAME_POSE (v2), by driver frame parity (even, odd): rendered
         * head rotation = head(pose) * frameDelta, in head axes. Identity where none came.
         */
        public final float[][] frameDelta = {{0f, 0f, 0f, 1f}, {0f, 0f, 0f, 1f}};
        public final boolean[] hasFrameDelta = new boolean[2];
        /** Parity of the last FRAME_POSE received for this pose. */
        public int latestParity;
    }

    public synchronized void add(long poseId, float[] qXyzw, long sensorTimestampUs) {
        add(poseId, qXyzw, qXyzw, sensorTimestampUs);
    }

    /**
     * @param qSent rotation sent to the bridge for this pose ID (what the PC renders with)
     * @param qRaw  the sensor's rotation at the sample time
     */
    public synchronized void add(long poseId, float[] qSent, float[] qRaw, long sensorTimestampUs) {
        ids[next] = poseId;
        System.arraycopy(qSent, 0, quats, next * 4, 4);
        System.arraycopy(qRaw, 0, rawQuats, next * 4, 4);
        sensorTsUs[next] = sensorTimestampUs;
        hasFrameDelta[next * 2] = false;
        hasFrameDelta[next * 2 + 1] = false;
        next = (next + 1) % CAPACITY;
        if (count < CAPACITY) {
            count++;
        }
    }

    /**
     * Finds the pose whose ID matches {@code poseId32} in its low 32 bits (the pose mark only
     * carries 32 bits).
     *
     * @return false if it is not (or no longer) in the history
     */
    public synchronized boolean find(long poseId32, Entry out) {
        long want = poseId32 & 0xFFFFFFFFL;
        // Newest first: a frame is almost always for a recent pose
        for (int k = 1; k <= count; k++) {
            int i = (next - k + CAPACITY) % CAPACITY;
            if ((ids[i] & 0xFFFFFFFFL) == want) {
                copy(i, out);
                return true;
            }
        }
        return false;
    }

    /**
     * Records the bridge's FRAME_POSE for a pose (full 64-bit ID) and driver frame. A later
     * frame of the same parity replaces the earlier one.
     *
     * @return false if the pose is not in the history
     */
    public synchronized boolean setFrameDelta(long poseId, long frameIndex, float[] deltaXyzw) {
        int parity = (int) (frameIndex & 1);
        for (int k = 1; k <= count; k++) {
            int i = (next - k + CAPACITY) % CAPACITY;
            if (ids[i] == poseId) {
                int slot = i * 2 + parity;
                System.arraycopy(deltaXyzw, 0, frameDeltas, slot * 4, 4);
                hasFrameDelta[slot] = true;
                latestParity[i] = parity;
                return true;
            }
        }
        return false;
    }

    // FRAME_POSEs by driver frame index, for marks that carry the frame index (RENDER_INFO
    // flag bit 1, SteamVR prediction on): every frame has its own key
    private static final int FRAMES = 256;
    private final long[] frameIdx = new long[FRAMES];
    private final long[] framePoseIds = new long[FRAMES];
    private final float[] frameDeltaByIndex = new float[FRAMES * 4];
    private int frameNext;
    private int frameCount;

    /** A FRAME_POSE looked up by frame index. */
    public static final class FrameEntry {
        public long frameIndex;
        public long poseId;
        public final float[] delta = new float[4];
    }

    /** Records a FRAME_POSE by its driver frame index (and by pose, see setFrameDelta). */
    public synchronized void addFramePose(long frameIndex, long poseId, float[] deltaXyzw) {
        frameIdx[frameNext] = frameIndex;
        framePoseIds[frameNext] = poseId;
        System.arraycopy(deltaXyzw, 0, frameDeltaByIndex, frameNext * 4, 4);
        frameNext = (frameNext + 1) % FRAMES;
        if (frameCount < FRAMES) {
            frameCount++;
        }
    }

    /**
     * Finds the FRAME_POSE of the frame whose index has these low 32 bits (what the mark
     * carries). False if none came: the driver could not match that frame, so no warp.
     */
    public synchronized boolean findFrame(long frameIndex32, FrameEntry out) {
        long want = frameIndex32 & 0xFFFFFFFFL;
        for (int k = 1; k <= frameCount; k++) {
            int i = (frameNext - k + FRAMES) % FRAMES;
            if ((frameIdx[i] & 0xFFFFFFFFL) == want) {
                out.frameIndex = frameIdx[i];
                out.poseId = framePoseIds[i];
                System.arraycopy(frameDeltaByIndex, i * 4, out.delta, 0, 4);
                return true;
            }
        }
        return false;
    }

    /** @return false if no pose was sent yet */
    public synchronized boolean latest(Entry out) {
        if (count == 0) {
            return false;
        }
        copy((next - 1 + CAPACITY) % CAPACITY, out);
        return true;
    }

    /** Gyro rate and the predictor shared by the sender and the renderer. */
    public HeadPrediction prediction() {
        return prediction;
    }

    /** Sample-to-photon latency the renderer measures, us. The sender predicts by it. */
    public void setTargetLatencyUs(long us) {
        targetLatencyUs = us;
    }

    public long getTargetLatencyUs() {
        return targetLatencyUs;
    }

    public synchronized void clear() {
        next = 0;
        count = 0;
        frameNext = 0;
        frameCount = 0;
    }

    private void copy(int i, Entry out) {
        out.poseId = ids[i];
        System.arraycopy(quats, i * 4, out.q, 0, 4);
        System.arraycopy(rawQuats, i * 4, out.raw, 0, 4);
        out.sensorTimestampUs = sensorTsUs[i];
        out.latestParity = latestParity[i];
        for (int p = 0; p < 2; p++) {
            int slot = i * 2 + p;
            out.hasFrameDelta[p] = hasFrameDelta[slot];
            if (hasFrameDelta[slot]) {
                System.arraycopy(frameDeltas, slot * 4, out.frameDelta[p], 0, 4);
            } else {
                out.frameDelta[p][0] = 0f;
                out.frameDelta[p][1] = 0f;
                out.frameDelta[p][2] = 0f;
                out.frameDelta[p][3] = 1f;
            }
        }
    }
}
