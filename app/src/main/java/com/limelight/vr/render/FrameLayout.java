package com.limelight.vr.render;

import com.limelight.vr.VrProtocol;

/**
 * Where the two eye images and the pose mark are in a decoded frame, and which field of view
 * each eye image covers.
 *
 * <p>Without RENDER_INFO from the bridge: the left half of the frame is the left eye, the
 * right half the right eye, with the FOV the client assumed, and the mark in 16 px cells.
 * With it (protocol v2) everything comes from what the driver actually renders: eye size,
 * rows above the eyes for the mark ({@code image_top}), mark cell size and FOV.</p>
 *
 * <p>Texture coordinates are in the whole frame, 0..1, v = 1 at the top (after the
 * SurfaceTexture transform).</p>
 */
public final class FrameLayout {
    /** Per eye: u0, v0, width, height of the eye image in frame texture coordinates. */
    public final float[][] eyeRect = new float[2][];
    /** Per eye: tangents left, right, bottom, top of the eye image. */
    public final float[][] imageTan = new float[2][];
    /**
     * Part of the left eye image to hide (the mark plus half a cell), as a fraction of the eye
     * image from its top left: u, v. 0 = nothing to hide.
     */
    public final float markHideU;
    public final float markHideV;
    /** Pose mark cell in frame pixels, 0 = no mark to read. */
    public final int markCellPx;

    private FrameLayout(float markHideU, float markHideV, int markCellPx) {
        this.markHideU = markHideU;
        this.markHideV = markHideV;
        this.markCellPx = markCellPx;
    }

    /**
     * @param tanLeftEye left eye tangents (left, right, bottom, top) assumed without RENDER_INFO
     * @param info       RENDER_INFO from the bridge, or null
     * @param hideMark   hide the mark if it lies inside the left eye image
     */
    public static FrameLayout compute(int videoWidth, int videoHeight, float[] tanLeftEye,
                                      VrProtocol.RenderInfo info, boolean hideMark) {
        float w = Math.max(1, videoWidth);
        float h = Math.max(1, videoHeight);

        float[] tanL;
        float eyeW, eyeH, top;
        int cell;
        if (info != null) {
            tanL = new float[]{info.tanOuter, info.tanInner, info.tanDown, info.tanUp};
            eyeW = Math.min(info.eyeWidth, w / 2);
            top = Math.min(info.imageTop, h - 1);
            eyeH = Math.min(info.eyeHeight, h - top);
            cell = info.markCellPx;
        } else {
            tanL = tanLeftEye;
            eyeW = w / 2;
            eyeH = h;
            top = 0;
            cell = PoseMark.DEFAULT_CELL_PX;
        }

        float hideU = 0, hideV = 0;
        // The mark is at frame (0, 0); it is inside the left eye only when there is no strip
        if (hideMark && cell > 0 && top < PoseMark.ROWS * cell) {
            float margin = cell / 2f;
            hideU = Math.min(1f, (PoseMark.COLS * cell + margin) / eyeW);
            hideV = Math.min(1f, Math.max(0f, PoseMark.ROWS * cell + margin - top) / eyeH);
        }

        FrameLayout l = new FrameLayout(hideU, hideV, cell);
        float v0 = 1f - (top + eyeH) / h;
        float dv = eyeH / h;
        float du = eyeW / w;
        l.eyeRect[0] = new float[]{0f, v0, du, dv};
        l.eyeRect[1] = new float[]{du, v0, du, dv};
        l.imageTan[0] = tanL;
        l.imageTan[1] = new float[]{tanL[1], tanL[0], tanL[2], tanL[3]};
        return l;
    }
}
