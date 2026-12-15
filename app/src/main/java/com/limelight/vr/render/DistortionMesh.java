package com.limelight.vr.render;

/**
 * Lens distortion mesh for one eye, built like the Cardboard SDK's: a regular grid over the
 * perceived field of view (tan-angle units), each vertex placed on the screen where the lens
 * makes that direction appear.
 *
 * <p>Vertex positions are normalized device coordinates of the whole screen. Texture
 * coordinates are in the eye's own image, 0..1, measured from its bottom-left corner, and
 * fall outside 0..1 where the viewer sees past the image the PC rendered; the shader paints
 * those parts black.</p>
 */
public final class DistortionMesh {
    public static final int RESOLUTION = 40;

    public enum Eye { LEFT, RIGHT }

    /** x, y per vertex. */
    public final float[] positions;
    /** u, v per vertex. */
    public final float[] texCoords;
    /** Triangle list. */
    public final short[] indices;

    /** Perceived field of view of this eye in tan-angle units: left, right, bottom, top. */
    public final float[] fovTan;

    /**
     * @param screenWidthMeters  physical width of the screen in landscape
     * @param screenHeightMeters physical height of the screen in landscape
     * @param imageTanHalfWidth  tan(horizontal FOV / 2) of the eye image the PC renders
     * @param imageAspect        eye image width / height
     */
    public DistortionMesh(Eye eye, ViewerProfile viewer, float screenWidthMeters, float screenHeightMeters,
                          float imageTanHalfWidth, float imageAspect) {
        final float d = viewer.screenToLensDistance;
        final float eyeX = eye == Eye.LEFT
                ? (screenWidthMeters - viewer.interLensDistance) / 2
                : (screenWidthMeters + viewer.interLensDistance) / 2;
        final float eyeY = viewer.eyeOffsetYMeters(screenHeightMeters);

        // Field of view: limited by the viewer and by where the screen ends (Cardboard's
        // CalculateFov). Computed for the left eye, then mirrored.
        float outer = (screenWidthMeters - viewer.interLensDistance) / 2;
        float inner = viewer.interLensDistance / 2;
        float bottom = eyeY;
        float top = screenHeightMeters - eyeY;
        float tOuter = Math.min(viewer.distortRadius(outer / d), tanDeg(viewer.fovHalfDegrees[0]));
        float tInner = Math.min(viewer.distortRadius(inner / d), tanDeg(viewer.fovHalfDegrees[1]));
        float tBottom = Math.min(viewer.distortRadius(bottom / d), tanDeg(viewer.fovHalfDegrees[2]));
        float tTop = Math.min(viewer.distortRadius(top / d), tanDeg(viewer.fovHalfDegrees[3]));
        fovTan = eye == Eye.LEFT
                ? new float[]{tOuter, tInner, tBottom, tTop}
                : new float[]{tInner, tOuter, tBottom, tTop};

        final float imageTanHalfHeight = imageTanHalfWidth / imageAspect;

        int n = RESOLUTION;
        positions = new float[n * n * 2];
        texCoords = new float[n * n * 2];
        for (int row = 0; row < n; row++) {
            float py = -fovTan[2] + (fovTan[2] + fovTan[3]) * row / (n - 1);
            for (int col = 0; col < n; col++) {
                float px = -fovTan[0] + (fovTan[0] + fovTan[1]) * col / (n - 1);

                // Where on the screen (tan units from the lens center) this direction appears
                float r = (float) Math.sqrt(px * px + py * py);
                float sx = px, sy = py;
                if (r > 0) {
                    float scale = viewer.distortRadiusInverse(r) / r;
                    sx *= scale;
                    sy *= scale;
                }
                float mx = eyeX + sx * d;
                float my = eyeY + sy * d;

                int i = (row * n + col) * 2;
                positions[i] = 2 * mx / screenWidthMeters - 1;
                positions[i + 1] = 2 * my / screenHeightMeters - 1;
                texCoords[i] = 0.5f + px / (2 * imageTanHalfWidth);
                texCoords[i + 1] = 0.5f + py / (2 * imageTanHalfHeight);
            }
        }

        indices = new short[(n - 1) * (n - 1) * 6];
        int k = 0;
        for (int row = 0; row < n - 1; row++) {
            for (int col = 0; col < n - 1; col++) {
                short a = (short) (row * n + col);
                short b = (short) (a + 1);
                short c = (short) (a + n);
                short e = (short) (c + 1);
                indices[k++] = a;
                indices[k++] = b;
                indices[k++] = c;
                indices[k++] = b;
                indices[k++] = e;
                indices[k++] = c;
            }
        }
    }

    private static float tanDeg(float deg) {
        return (float) Math.tan(Math.toRadians(deg));
    }
}
