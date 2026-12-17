package com.limelight.vr;

import android.app.Activity;
import android.util.DisplayMetrics;
import android.view.Display;
import android.view.Surface;

import com.limelight.LimeLog;
import com.limelight.vr.render.DistortionMesh;
import com.limelight.vr.render.Reprojection;
import com.limelight.vr.render.VrVideoRenderer;

/** Glue between Game and the VR video renderer. */
public final class VrRendering {
    private static final float METERS_PER_INCH = 0.0254f;

    /**
     * Until the bridge sends RENDER_INFO (protocol v2, which then gives the real FOV), assume
     * the driver's default: a symmetric FOV with the wider side of each axis.
     */
    static final boolean DRIVER_FOV_IS_SYMMETRIC = true;

    /** A started renderer and what to tell the bridge about it. */
    public static final class Result {
        public final VrVideoRenderer renderer;
        /** Null when the display info is not sent (the PC then renders with its own FOV). */
        public final VrProtocol.DisplayInfo displayInfo;

        Result(VrVideoRenderer renderer, VrProtocol.DisplayInfo displayInfo) {
            this.renderer = renderer;
            this.displayInfo = displayInfo;
        }
    }

    private VrRendering() {}

    /**
     * Starts a renderer drawing into {@code output}.
     *
     * @return the running renderer, or null if it could not start (the caller then shows the
     *         plain video)
     */
    public static Result start(Activity activity, VrSettings settings, Surface output,
                               int outputWidth, int outputHeight, int videoWidth, int videoHeight) {
        Display display = activity.getWindowManager().getDefaultDisplay();
        DisplayMetrics dm = new DisplayMetrics();
        display.getRealMetrics(dm);

        VrVideoRenderer.Config c = new VrVideoRenderer.Config();
        c.viewer = settings.viewer;
        c.videoWidth = videoWidth;
        c.videoHeight = videoHeight;
        c.reproject = settings.reprojection;
        c.predict = settings.prediction;
        c.refreshHz = display.getRefreshRate();
        c.mount = Reprojection.Mount.fromDisplayRotation(display.getRotation());
        if (settings.screenWidthMm > 0) {
            c.screenWidthMeters = settings.screenWidthMm / 1000f;
            c.screenHeightMeters = c.screenWidthMeters * outputHeight / outputWidth;
        } else {
            c.screenWidthMeters = outputWidth / dm.xdpi * METERS_PER_INCH;
            c.screenHeightMeters = outputHeight / dm.ydpi * METERS_PER_INCH;
        }
        LimeLog.info(String.format(java.util.Locale.ROOT, "VR: screen %.1f x %.1f mm (dpi %.0f x %.0f)",
                c.screenWidthMeters * 1000, c.screenHeightMeters * 1000, dm.xdpi, dm.ydpi));

        VrProtocol.DisplayInfo info = null;
        if (settings.sendDisplayInfo) {
            // Ask the PC to render exactly what the lenses show
            float[] lens = DistortionMesh.lensFovTan(DistortionMesh.Eye.LEFT, c.viewer,
                    c.screenWidthMeters, c.screenHeightMeters);
            info = new VrProtocol.DisplayInfo(videoWidth, videoHeight, display.getRefreshRate(),
                    c.viewer.interLensDistance, lens[0], lens[1], lens[3], lens[2]);
            c.imageTanLeftEye = imageTanForDriver(info);
        } else {
            float t = (float) Math.tan(Math.toRadians(settings.imageFovDegrees / 2));
            float tv = t / ((videoWidth / 2f) / videoHeight);
            c.imageTanLeftEye = new float[]{t, t, tv, tv};
        }

        VrVideoRenderer r = new VrVideoRenderer(output, outputWidth, outputHeight, c);
        try {
            r.start();
            return new Result(r, info);
        } catch (RuntimeException e) {
            LimeLog.severe("VR: cannot start renderer, falling back to plain video: " + e);
            r.stop();
            return null;
        }
    }

    /** Left eye image tangents (left, right, bottom, top) the driver renders for {@code info}. */
    static float[] imageTanForDriver(VrProtocol.DisplayInfo info) {
        if (DRIVER_FOV_IS_SYMMETRIC) {
            float h = Math.max(info.tanLeft, info.tanRight);
            float v = Math.max(info.tanUp, info.tanDown);
            return new float[]{h, h, v, v};
        }
        return new float[]{info.tanLeft, info.tanRight, info.tanDown, info.tanUp};
    }
}
