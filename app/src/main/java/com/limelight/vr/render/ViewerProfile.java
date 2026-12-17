package com.limelight.vr.render;

/**
 * Optical parameters of a phone VR viewer, in the same terms as the Cardboard SDK's
 * {@code DeviceParams} (proto/cardboard_device.proto), so a viewer QR code profile fills it directly.
 */
public final class ViewerProfile {
    public enum VerticalAlignment { BOTTOM, CENTER, TOP }

    /** Distance between the two lens centers, meters. */
    public final float interLensDistance;
    /** Distance from the screen to the lenses, meters. */
    public final float screenToLensDistance;
    /** Distance from the tray (screen edge resting on the viewer) to the lens centers, meters. */
    public final float trayToLensDistance;
    public final VerticalAlignment verticalAlignment;
    /** Left eye field of view limits in degrees: outer, inner, bottom, top. */
    public final float[] fovHalfDegrees;
    /** Radial distortion polynomial coefficients k1, k2, ... */
    public final float[] distortionCoeffs;

    public ViewerProfile(float interLensDistance, float screenToLensDistance, float trayToLensDistance,
                         VerticalAlignment verticalAlignment, float[] fovHalfDegrees,
                         float[] distortionCoeffs) {
        if (fovHalfDegrees.length != 4) {
            throw new IllegalArgumentException("fovHalfDegrees needs 4 values");
        }
        this.interLensDistance = interLensDistance;
        this.screenToLensDistance = screenToLensDistance;
        this.trayToLensDistance = trayToLensDistance;
        this.verticalAlignment = verticalAlignment;
        this.fovHalfDegrees = fovHalfDegrees.clone();
        this.distortionCoeffs = distortionCoeffs.clone();
    }

    /** Google Cardboard v1 (I/O 2014), values from the Cardboard SDK. */
    public static ViewerProfile cardboardV1() {
        return new ViewerProfile(0.060f, 0.042f, 0.035f, VerticalAlignment.BOTTOM,
                new float[]{40, 40, 40, 40}, new float[]{0.441f, 0.156f});
    }

    /**
     * Google Cardboard I/O 2015, from its own QR code (the example link in the Cardboard SDK's
     * cardboard.h). Many viewers copy it; the exact values of a given viewer come from its QR.
     */
    public static ViewerProfile cardboard2015() {
        return new ViewerProfile(0.0639f, 0.0364f, 0.035f, VerticalAlignment.BOTTOM,
                new float[]{50, 50, 50, 50}, new float[]{0.2416f, 0.3013f});
    }

    /** r_perceived = r_screen * (1 + k1 r^2 + k2 r^4 + ...), in tan-angle units. */
    public float distortRadius(float r) {
        float r2 = r * r;
        float ret = 0;
        for (int i = distortionCoeffs.length - 1; i >= 0; i--) {
            ret = r2 * (ret + distortionCoeffs[i]);
        }
        return (ret + 1) * r;
    }

    /** Inverse of {@link #distortRadius} by the secant method, as the Cardboard SDK does. */
    public float distortRadiusInverse(float radius) {
        if (radius == 0) {
            return 0;
        }
        float r0 = radius / 2;
        float r1 = radius / 3;
        float dr0 = radius - distortRadius(r0);
        for (int i = 0; i < 100 && Math.abs(r1 - r0) > 0.0001f; i++) {
            float dr1 = radius - distortRadius(r1);
            float r2 = r1 - dr1 * ((r1 - r0) / (dr1 - dr0));
            r0 = r1;
            r1 = r2;
            dr0 = dr1;
        }
        return r1;
    }

    /** Height of the lens centers above the bottom edge of the screen, meters. */
    public float eyeOffsetYMeters(float screenHeightMeters) {
        final float border = 0.003f; // same default as the Cardboard SDK
        switch (verticalAlignment) {
            case BOTTOM:
                return trayToLensDistance - border;
            case TOP:
                return screenHeightMeters - trayToLensDistance - border;
            case CENTER:
            default:
                return screenHeightMeters / 2;
        }
    }
}
