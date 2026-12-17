package com.limelight.vr;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class HeadPredictionTest {
    @Test
    public void constantRateIntegrates() {
        HeadPrediction p = new HeadPrediction();
        // 90 degrees per second about device Z
        float w = (float) Math.toRadians(90);
        for (int i = 0; i < 100; i++) {
            p.onGyro(0f, 0f, w, 1_000_000L + i * 5_000L);
        }
        float[] q = {0f, 0f, 0f, 1f};
        float[] out = new float[4];
        assertTrue(p.predict(q, 0.5f, 1_495_000L, out));
        // 45 degrees about Z
        assertEquals(Math.sin(Math.toRadians(22.5)), out[2], 1e-4);
        assertEquals(Math.cos(Math.toRadians(22.5)), out[3], 1e-4);
    }

    @Test
    public void bodyFrameRate() {
        // Device already turned 90 degrees about world Z; a body X rate must stay about body X
        float h = (float) Math.sqrt(0.5);
        float[] q = {0f, 0f, h, h};
        float[] out = new float[4];
        HeadPrediction.rotate(q, (float) Math.toRadians(20), 0f, 0f, 1f, out);
        float[] r = {(float) Math.sin(Math.toRadians(10)), 0f, 0f, (float) Math.cos(Math.toRadians(10))};
        float[] want = com.limelight.vr.render.ReprojectionTestAccess.mul(q, r);
        for (int i = 0; i < 4; i++) {
            assertEquals(want[i], out[i], 1e-5);
        }
    }

    @Test
    public void lowPassSmoothsNoise() {
        HeadPrediction p = new HeadPrediction();
        // Alternating noise around 1 rad/s at 200 Hz
        for (int i = 0; i < 400; i++) {
            p.onGyro(0f, 0f, 1f + (i % 2 == 0 ? 0.5f : -0.5f), i * 5_000L + 5_000L);
        }
        float[] out = new float[4];
        p.predict(new float[]{0f, 0f, 0f, 1f}, 1f, 2_000_000L, out);
        float angle = 2f * (float) Math.atan2(out[2], out[3]);
        assertEquals(1f, angle, 0.2f);
    }

    @Test
    public void staleOrMissingGyroDoesNothing() {
        HeadPrediction p = new HeadPrediction();
        float[] q = {0.1f, 0.2f, 0.3f, 0.927f};
        float[] out = new float[4];
        assertFalse(p.predict(q, 0.05f, 0L, out));
        assertEquals(q[2], out[2], 0f);
        p.onGyro(1f, 1f, 1f, 1_000_000L);
        assertFalse(p.predict(q, 0.05f, 1_000_000L + 100_000L, out));
        assertEquals(q[0], out[0], 0f);
    }
}
