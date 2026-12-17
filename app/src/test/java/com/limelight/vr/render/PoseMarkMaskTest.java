package com.limelight.vr.render;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class PoseMarkMaskTest {
    @Test
    public void coversTheMarkPlusMarginAt720p() {
        // 1280x720 SBS: each eye is 640 px wide; the mark is 192 x 64 px
        float[] m = VrVideoRenderer.poseMarkSize(1280, 720);
        assertTrue(m[0] * 640 >= 192);
        assertTrue(m[1] * 720 >= 64);
        assertEquals(200f / 640f, m[0], 1e-6);
        assertEquals(72f / 720f, m[1], 1e-6);
    }

    @Test
    public void clampsOnTinyVideo() {
        float[] m = VrVideoRenderer.poseMarkSize(200, 40);
        assertEquals(1f, m[0], 0);
        assertEquals(1f, m[1], 0);
    }

    @Test
    public void noMaskWithoutVideoSize() {
        float[] m = VrVideoRenderer.poseMarkSize(0, 0);
        assertEquals(0f, m[0], 0);
        assertEquals(0f, m[1], 0);
    }
}
