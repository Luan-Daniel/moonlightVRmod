package com.limelight.vr;

import android.app.Activity;
import android.util.DisplayMetrics;
import android.view.Surface;

import com.limelight.LimeLog;
import com.limelight.vr.render.VrVideoRenderer;

/** Glue between Game and the VR video renderer. */
public final class VrRendering {
    private static final float METERS_PER_INCH = 0.0254f;

    private VrRendering() {}

    /**
     * Starts a renderer drawing into {@code output}.
     *
     * @return the running renderer, or null if it could not start (the caller then shows the
     *         plain video)
     */
    public static VrVideoRenderer start(Activity activity, VrSettings settings, Surface output,
                                        int outputWidth, int outputHeight, int videoWidth, int videoHeight) {
        DisplayMetrics dm = new DisplayMetrics();
        activity.getWindowManager().getDefaultDisplay().getRealMetrics(dm);

        VrVideoRenderer.Config c = new VrVideoRenderer.Config();
        c.viewer = settings.viewer;
        c.videoWidth = videoWidth;
        c.videoHeight = videoHeight;
        c.imageFovDegrees = settings.imageFovDegrees;
        if (settings.screenWidthMm > 0) {
            c.screenWidthMeters = settings.screenWidthMm / 1000f;
            c.screenHeightMeters = c.screenWidthMeters * outputHeight / outputWidth;
        } else {
            c.screenWidthMeters = outputWidth / dm.xdpi * METERS_PER_INCH;
            c.screenHeightMeters = outputHeight / dm.ydpi * METERS_PER_INCH;
        }
        LimeLog.info(String.format(java.util.Locale.ROOT, "VR: screen %.1f x %.1f mm (dpi %.0f x %.0f)",
                c.screenWidthMeters * 1000, c.screenHeightMeters * 1000, dm.xdpi, dm.ydpi));

        VrVideoRenderer r = new VrVideoRenderer(output, outputWidth, outputHeight, c);
        try {
            r.start();
            return r;
        } catch (RuntimeException e) {
            LimeLog.severe("VR: cannot start renderer, falling back to plain video: " + e);
            r.stop();
            return null;
        }
    }
}
