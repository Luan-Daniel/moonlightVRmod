package com.limelight.vr.render;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;

import com.limelight.vr.VrProtocol;

import org.junit.Test;

public class FrameLayoutTest {
    private static final float[] TAN = {1f, 1f, 1.2f, 1.2f};

    @Test
    public void withoutRenderInfoTheHalvesAreTheEyes() {
        FrameLayout l = FrameLayout.compute(1280, 720, TAN, null, true);
        assertArrayEquals(new float[]{0f, 0f, 0.5f, 1f}, l.eyeRect[0], 1e-6f);
        assertArrayEquals(new float[]{0.5f, 0f, 0.5f, 1f}, l.eyeRect[1], 1e-6f);
        assertArrayEquals(TAN, l.imageTan[0], 0f);
        assertEquals(16, l.markCellPx);
        // 12 x 4 cells of 16 px plus half a cell: 200 x 72 px of a 640 x 720 eye
        assertEquals(200f / 640f, l.markHideU, 1e-6);
        assertEquals(72f / 720f, l.markHideV, 1e-6);
    }

    @Test
    public void noHidingWhenAsked() {
        FrameLayout l = FrameLayout.compute(1280, 720, TAN, null, false);
        assertEquals(0f, l.markHideU, 0);
        assertEquals(0f, l.markHideV, 0);
    }

    @Test
    public void renderInfoGivesFovAndMirrorsTheRightEye() {
        VrProtocol.RenderInfo info = new VrProtocol.RenderInfo(1200, 1080, 0, 16, 1, 1.25f, 1.0f, 1.5f, 1.4f);
        FrameLayout l = FrameLayout.compute(2400, 1080, TAN, info, true);
        // left, right, bottom, top
        assertArrayEquals(new float[]{1.25f, 1.0f, 1.4f, 1.5f}, l.imageTan[0], 0f);
        assertArrayEquals(new float[]{1.0f, 1.25f, 1.4f, 1.5f}, l.imageTan[1], 0f);
        assertArrayEquals(new float[]{0.5f, 0f, 0.5f, 1f}, l.eyeRect[1], 1e-6f);
    }

    @Test
    public void markStripMovesTheEyesDownAndNeedsNoHiding() {
        // 64 rows of mark strip above 1016-row eyes in a 1080-row stream
        VrProtocol.RenderInfo info = new VrProtocol.RenderInfo(1200, 1016, 64, 16, 1, 1f, 1f, 1f, 1f);
        FrameLayout l = FrameLayout.compute(2400, 1080, TAN, info, true);
        assertEquals(0f, l.eyeRect[0][1], 1e-6);              // eyes reach the bottom
        assertEquals(1016f / 1080f, l.eyeRect[0][3], 1e-6);   // and stop below the strip
        assertEquals(0f, l.markHideU, 0);
        assertEquals(0f, l.markHideV, 0);
        // but the rows blended with the strip are
        assertEquals(4f / 1016f, l.stripGuardV, 1e-6);
    }

    @Test
    public void noStripNoGuard() {
        assertEquals(0f, FrameLayout.compute(1280, 720, TAN, null, true).stripGuardV, 0);
    }

    @Test
    public void noMarkMeansNothingToReadOrHide() {
        VrProtocol.RenderInfo info = new VrProtocol.RenderInfo(1200, 1080, 0, 0, 0, 1f, 1f, 1f, 1f);
        FrameLayout l = FrameLayout.compute(2400, 1080, TAN, info, true);
        assertEquals(0, l.markCellPx);
        assertEquals(0f, l.markHideU, 0);
    }

    @Test
    public void biggerCellsHideMore() {
        VrProtocol.RenderInfo info = new VrProtocol.RenderInfo(1200, 1080, 0, 24, 1, 1f, 1f, 1f, 1f);
        FrameLayout l = FrameLayout.compute(2400, 1080, TAN, info, true);
        assertEquals((12 * 24 + 12) / 1200f, l.markHideU, 1e-6);
        assertEquals((4 * 24 + 12) / 1080f, l.markHideV, 1e-6);
    }
}
