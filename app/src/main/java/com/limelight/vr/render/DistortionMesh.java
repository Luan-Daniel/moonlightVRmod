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
    /**
     * Direction this vertex shows, tan-angle units (x right, y up), per vertex. The
     * renderer maps it into the eye image itself so it can rotate it first (reprojection).
     */
    public final float[] tanCoords;
    /** Triangle list. */
    public final short[] indices;

    /** Perceived field of view of this eye in tan-angle units: left, right, bottom, top. */
    public final float[] fovTan;

    /**
     * Mesh for an eye image with a symmetric field of view.
     *
     * @param screenWidthMeters  physical width of the screen in landscape
     * @param screenHeightMeters physical height of the screen in landscape
     * @param imageTanHalfWidth  tan(horizontal FOV / 2) of the eye image the PC renders
     * @param imageAspect        eye image width / height
     */
    public DistortionMesh(Eye eye, ViewerProfile viewer, float screenWidthMeters, float screenHeightMeters,
                          float imageTanHalfWidth, float imageAspect) {
        this(eye, viewer, screenWidthMeters, screenHeightMeters, new float[]{
                imageTanHalfWidth, imageTanHalfWidth,
                imageTanHalfWidth / imageAspect, imageTanHalfWidth / imageAspect});
    }

    /**
     * @param imageTan field of view of this eye's image as rendered on the PC, positive
     *                 tangents: left, right, bottom, top
     */
    public DistortionMesh(Eye eye, ViewerProfile viewer, float screenWidthMeters, float screenHeightMeters,
                          float[] imageTan) {
        final float d = viewer.screenToLensDistance;
        final float eyeX = eye == Eye.LEFT
                ? (screenWidthMeters - viewer.interLensDistance) / 2
                : (screenWidthMeters + viewer.interLensDistance) / 2;
        final float eyeY = viewer.eyeOffsetYMeters(screenHeightMeters);

        fovTan = lensFovTan(eye, viewer, screenWidthMeters, screenHeightMeters);
        final float imgW = imageTan[0] + imageTan[1];
        final float imgH = imageTan[2] + imageTan[3];

        int n = RESOLUTION;
        positions = new float[n * n * 2];
        texCoords = new float[n * n * 2];
        tanCoords = new float[n * n * 2];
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
                texCoords[i] = (px + imageTan[0]) / imgW;
                texCoords[i + 1] = (py + imageTan[2]) / imgH;
                tanCoords[i] = px;
                tanCoords[i + 1] = py;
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

    /**
     * Field of view the viewer gives this eye on this screen, as positive tangents: left,
     * right, bottom, top. Limited by the viewer's lens FOV and by where the screen ends
     * (Cardboard SDK's CalculateFov). The right eye mirrors the left.
     */
    public static float[] lensFovTan(Eye eye, ViewerProfile viewer, float screenWidthMeters,
                                     float screenHeightMeters) {
        final float d = viewer.screenToLensDistance;
        final float eyeY = viewer.eyeOffsetYMeters(screenHeightMeters);
        float outer = (screenWidthMeters - viewer.interLensDistance) / 2;
        float inner = viewer.interLensDistance / 2;
        float tOuter = Math.min(viewer.distortRadius(outer / d), tanDeg(viewer.fovHalfDegrees[0]));
        float tInner = Math.min(viewer.distortRadius(inner / d), tanDeg(viewer.fovHalfDegrees[1]));
        float tBottom = Math.min(viewer.distortRadius(eyeY / d), tanDeg(viewer.fovHalfDegrees[2]));
        float tTop = Math.min(viewer.distortRadius((screenHeightMeters - eyeY) / d), tanDeg(viewer.fovHalfDegrees[3]));
        return eye == Eye.LEFT
                ? new float[]{tOuter, tInner, tBottom, tTop}
                : new float[]{tInner, tOuter, tBottom, tTop};
    }

    private static float tanDeg(float deg) {
        return (float) Math.tan(Math.toRadians(deg));
    }
}
