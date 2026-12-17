package com.limelight.vr;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class PoseHistoryTest {
    @Test
    public void findsByLow32Bits() {
        PoseHistory h = new PoseHistory();
        h.add(0x1_0000_0005L, new float[]{0.1f, 0.2f, 0.3f, 0.9f}, 777L);
        PoseHistory.Entry e = new PoseHistory.Entry();
        assertTrue(h.find(5L, e));
        assertEquals(0x1_0000_0005L, e.poseId);
        assertEquals(0.3f, e.q[2], 0f);
        assertEquals(777L, e.sensorTimestampUs);
    }

    @Test
    public void forgetsOldPoses() {
        PoseHistory h = new PoseHistory();
        for (int i = 1; i <= PoseHistory.CAPACITY + 10; i++) {
            h.add(i, new float[]{0, 0, 0, 1}, i);
        }
        PoseHistory.Entry e = new PoseHistory.Entry();
        assertFalse(h.find(5, e));
        assertTrue(h.find(11, e));
        assertTrue(h.latest(e));
        assertEquals(PoseHistory.CAPACITY + 10, e.poseId);
    }

    @Test
    public void emptyHistory() {
        PoseHistory h = new PoseHistory();
        PoseHistory.Entry e = new PoseHistory.Entry();
        assertFalse(h.latest(e));
        assertFalse(h.find(1, e));
    }

    @Test
    public void framePoseDeltaByIdAndParity() {
        PoseHistory h = new PoseHistory();
        h.add(7, new float[]{0, 0, 0, 1}, 1);
        h.add(8, new float[]{0, 0, 0, 1}, 2);
        PoseHistory.Entry e = new PoseHistory.Entry();
        assertTrue(h.find(7, e));
        assertFalse(e.hasFrameDelta[0]);
        assertFalse(e.hasFrameDelta[1]);
        assertEquals(1f, e.frameDelta[0][3], 0f);

        // Two consecutive driver frames rendered from pose 7, each with its own delta
        assertTrue(h.setFrameDelta(7, 40, new float[]{0f, 0.6f, 0f, 0.8f}));
        assertTrue(h.setFrameDelta(7, 41, new float[]{0f, 0.8f, 0f, 0.6f}));
        assertFalse(h.setFrameDelta(9, 42, new float[]{0f, 0f, 0f, 1f}));
        assertTrue(h.find(7, e));
        assertTrue(e.hasFrameDelta[0]);
        assertTrue(e.hasFrameDelta[1]);
        assertEquals(0.6f, e.frameDelta[0][1], 0f);
        assertEquals(0.8f, e.frameDelta[1][1], 0f);
        assertEquals(1, e.latestParity);

        // The slot is reused: the deltas must not stick to the new pose
        for (int i = 0; i < PoseHistory.CAPACITY; i++) {
            h.add(100 + i, new float[]{0, 0, 0, 1}, i);
        }
        assertTrue(h.find(100 + PoseHistory.CAPACITY - 2, e));
        assertFalse(e.hasFrameDelta[0]);
        assertFalse(e.hasFrameDelta[1]);
    }

    @Test
    public void framePosesByFrameIndex() {
        PoseHistory h = new PoseHistory();
        PoseHistory.FrameEntry f = new PoseHistory.FrameEntry();
        assertFalse(h.findFrame(5, f));
        h.addFramePose(0x1_0000_0005L, 42, new float[]{0f, 0.6f, 0f, 0.8f});
        h.addFramePose(0x1_0000_0006L, 42, new float[]{0f, 0.8f, 0f, 0.6f});
        assertTrue(h.findFrame(5, f));
        assertEquals(42, f.poseId);
        assertEquals(0.6f, f.delta[1], 0f);
        assertTrue(h.findFrame(6, f));
        assertEquals(0.8f, f.delta[1], 0f);
        for (int i = 0; i < 300; i++) {
            h.addFramePose(1000 + i, i, new float[]{0, 0, 0, 1});
        }
        assertFalse(h.findFrame(5, f));
        assertTrue(h.findFrame(1299, f));
    }
}
