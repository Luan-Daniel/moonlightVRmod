package com.limelight.vr.render;

import android.graphics.SurfaceTexture;
import android.opengl.EGL14;
import android.opengl.EGLConfig;
import android.opengl.EGLContext;
import android.opengl.EGLDisplay;
import android.opengl.EGLSurface;
import android.opengl.GLES11Ext;
import android.opengl.GLES20;
import android.view.Surface;

import com.limelight.LimeLog;
import com.limelight.vr.PoseHistory;
import com.limelight.vr.VrClock;
import com.limelight.vr.VrProtocol;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.FloatBuffer;
import java.nio.ShortBuffer;

/**
 * Draws the decoded stream as a stereo view for a phone VR viewer.
 *
 * <p>The decoder writes into a {@link SurfaceTexture} owned by this renderer (see
 * {@link #getDecoderSurface()}). Each new frame is drawn on the output surface (the stream
 * view) on a dedicated GL thread: the left half of the frame goes to the left eye and the
 * right half to the right eye, each through the viewer's lens distortion mesh.</p>
 *
 * <p>Before drawing, it reads the driver's pose mark from the frame (a tiny render pass and
 * a 12 x 4 pixel read back), looks the pose ID up in the {@link PoseHistory} and measures
 * how old the frame's pose is. With reprojection on, each eye's view directions are rotated
 * by the head motion since that pose before they are mapped into the frame (rotation-only
 * timewarp, see {@link Reprojection}).</p>
 *
 * <p>Uses OpenGL ES 2.0 so it runs everywhere the rest of the app does.</p>
 */
public final class VrVideoRenderer implements SurfaceTexture.OnFrameAvailableListener {
    public static final class Config {
        public ViewerProfile viewer;
        /** Physical size of the output surface in landscape, meters. */
        public float screenWidthMeters;
        public float screenHeightMeters;
        /** Size of the decoded video, pixels (both eyes side by side). */
        public int videoWidth;
        public int videoHeight;
        /**
         * Field of view of the left eye image as rendered on the PC, positive tangents:
         * left (outer), right (inner), bottom, top. The right eye mirrors it.
         */
        public float[] imageTanLeftEye;
        /**
         * Hide the driver's pose mark (top left of the left eye, see the bridge's
         * docs/pose-mark.md) instead of showing it to the user.
         */
        public boolean hidePoseMark = true;
        /** Read the pose mark of every frame (pose ID, latency stats, reprojection). */
        public boolean readPoseMark = true;
        /** Rotation-only reprojection with the pose from the mark. Needs readPoseMark. */
        public boolean reproject;
        /** Predict the head rotation with the gyroscope (timewarp target). */
        public boolean predict;
        /** Phone display refresh rate, Hz. */
        public float refreshHz = 60f;
        /** How the phone sits in the viewer, for the reprojection's head axes. */
        public Reprojection.Mount mount = Reprojection.Mount.LANDSCAPE_LEFT;
    }

    // aTan is the direction a vertex shows (tan units, current head pose). uDelta rotates it
    // into the head pose the frame was rendered with; uImageTan (left, right, bottom, top)
    // maps that direction into the eye image. With uDelta = identity this is a plain lookup.
    private static final String VERTEX_SHADER =
            "attribute vec2 aPosition;\n" +
            "attribute vec2 aTan;\n" +
            "uniform mat3 uDelta;\n" +
            "uniform vec4 uImageTan;\n" +
            "varying vec2 vTexCoord;\n" +
            "void main() {\n" +
            "  vec3 d = uDelta * vec3(aTan, -1.0);\n" +
            "  vec2 t = -d.z > 0.05 ? d.xy / -d.z : vec2(-100.0);\n" +
            "  vTexCoord = vec2((t.x + uImageTan.x) / (uImageTan.x + uImageTan.y),\n" +
            "                   (t.y + uImageTan.z) / (uImageTan.z + uImageTan.w));\n" +
            "  gl_Position = vec4(aPosition, 0.0, 1.0);\n" +
            "}\n";

    private static final String MARK_VERTEX_SHADER =
            "attribute vec2 aPosition;\n" +
            "void main() {\n" +
            "  gl_Position = vec4(aPosition, 0.0, 1.0);\n" +
            "}\n";

    // Drawn into a 12 x 4 target, one pixel per mark cell: the mean of four samples in the
    // central half of the cell (the edges are blurred by the encoder). Row 0 of the mark is
    // the top of the frame (v = 1) and the top row of the target.
    private static final String MARK_FRAGMENT_SHADER =
            "#extension GL_OES_EGL_image_external : require\n" +
            "#ifdef GL_FRAGMENT_PRECISION_HIGH\n" +
            "precision highp float;\n" +
            "#else\n" +
            "precision mediump float;\n" +
            "#endif\n" +
            "uniform samplerExternalOES uTexture;\n" +
            "uniform mat4 uTexMatrix;\n" +
            "uniform vec2 uCell;\n" +
            "float lum(vec2 uv) {\n" +
            "  vec3 c = texture2D(uTexture, (uTexMatrix * vec4(uv, 0.0, 1.0)).xy).rgb;\n" +
            "  return dot(c, vec3(0.299, 0.587, 0.114));\n" +
            "}\n" +
            "void main() {\n" +
            "  float col = floor(gl_FragCoord.x);\n" +
            "  float row = " + (PoseMark.ROWS - 1) + ".0 - floor(gl_FragCoord.y);\n" +
            "  vec2 c = vec2((col + 0.5) * uCell.x, 1.0 - (row + 0.5) * uCell.y);\n" +
            "  vec2 q = uCell * 0.25;\n" +
            "  float s = lum(c + vec2(-q.x, -q.y)) + lum(c + vec2(q.x, -q.y))\n" +
            "          + lum(c + vec2(-q.x, q.y)) + lum(c + vec2(q.x, q.y));\n" +
            "  gl_FragColor = vec4(vec3(s * 0.25), 1.0);\n" +
            "}\n";

    /** After this many frames in a row without a mark, look for it only now and then. */
    private static final int MARK_MISSES_BEFORE_BACKOFF = 120;
    private static final int MARK_BACKOFF_INTERVAL = 30;

    // The eye image is one half of the SBS frame: x is squeezed and offset per eye, then the
    // SurfaceTexture transform maps it to the real texture (which may be cropped or flipped).
    private static final String FRAGMENT_SHADER =
            "#extension GL_OES_EGL_image_external : require\n" +
            "precision mediump float;\n" +
            "uniform samplerExternalOES uTexture;\n" +
            "uniform mat4 uTexMatrix;\n" +
            "uniform vec4 uEyeRect;\n" +
            "uniform vec2 uMarkSize;\n" +
            "varying vec2 vTexCoord;\n" +
            "void main() {\n" +
            "  if (vTexCoord.x < 0.0 || vTexCoord.x > 1.0 || vTexCoord.y < 0.0 || vTexCoord.y > 1.0) {\n" +
            "    gl_FragColor = vec4(0.0, 0.0, 0.0, 1.0);\n" +
            "  } else {\n" +
            "    vec2 eye = vTexCoord;\n" +
            // Pose mark (top left of the left eye, v = 1 is the top): repeat the row under it
            "    if (eye.x < uMarkSize.x && eye.y > 1.0 - uMarkSize.y) {\n" +
            "      eye.y = 1.0 - uMarkSize.y;\n" +
            "    }\n" +
            "    vec2 uv = uEyeRect.xy + eye * uEyeRect.zw;\n" +
            "    gl_FragColor = texture2D(uTexture, (uTexMatrix * vec4(uv, 0.0, 1.0)).xy);\n" +
            "  }\n" +
            "}\n";

    private final Surface outputSurface;
    private final Config config;

    private final Object lock = new Object();
    private Thread thread;
    private boolean running;
    private boolean frameAvailable;
    private boolean outputSizeChanged;
    private int outputWidth;
    private int outputHeight;

    // Created on the GL thread, handed to the decoder
    private SurfaceTexture surfaceTexture;
    private Surface decoderSurface;
    private RuntimeException startError;

    private EGLDisplay eglDisplay = EGL14.EGL_NO_DISPLAY;
    private EGLContext eglContext = EGL14.EGL_NO_CONTEXT;
    private EGLSurface eglSurface = EGL14.EGL_NO_SURFACE;

    private int program;
    private int aPosition;
    private int aTan;
    private int uTexMatrix;
    private int uEyeRect;
    private int uMarkSize;
    private int uDelta;
    private int uImageTan;
    private int textureId;
    private final float[] texMatrix = new float[16];

    // Pose mark reader
    private int markProgram;
    private int markAPosition;
    private int markUTexMatrix;
    private int markUCell;
    private int markFramebuffer;
    private int markTexture;
    private FloatBuffer markQuad;
    private final ByteBuffer markPixels =
            ByteBuffer.allocateDirect(PoseMark.CELLS * 4).order(ByteOrder.nativeOrder());
    private final int[] markMeans = new int[PoseMark.CELLS];
    private final PoseMark.Result markResult = new PoseMark.Result();
    private int markMisses;
    private int markCellPx = PoseMark.DEFAULT_CELL_PX;
    /** Mark ID (low 32 bits) of the last frame with a known pose, -1 before the first. */
    private long lastMarkId = -1;
    private boolean lastMarkInverted;
    /** An inverted mark was seen: the driver alternates it, odd driver frames inverted. */
    private boolean markAlternates;
    /** RENDER_INFO flag bit 1: the mark carries the driver frame index. */
    private boolean markIsFrameIndex;
    private final PoseHistory.FrameEntry frameEntry = new PoseHistory.FrameEntry();
    /** RENDER_INFO said a FRAME_POSE comes for every frame (SteamVR prediction on). */
    private boolean framePosesExpected;
    /** RENDER_INFO waiting to be applied on the GL thread. */
    private VrProtocol.RenderInfo pendingRenderInfo;
    private boolean markReaderOk;

    private volatile PoseHistory poseHistory;
    private final PoseHistory.Entry renderedPose = new PoseHistory.Entry();
    private final PoseHistory.Entry currentPose = new PoseHistory.Entry();
    /** The head rotation when this frame lights up, for the timewarp. */
    private final float[] headNow = new float[4];
    private long latencyEmaUs;

    /** Most a timewarp sample is predicted forward: more means the sensor stalled. */
    private static final long MAX_WARP_PREDICTION_US = 50_000L;
    private final float[] delta = new float[9];
    private final VrFrameStats frameStats = new VrFrameStats();
    private long lastStatsLogUs;

    private final EyeBuffers[] eyes = new EyeBuffers[2];

    private long framesDrawn;

    private static final class EyeBuffers {
        FloatBuffer positions;
        ShortBuffer indices;
        int indexCount;
        /** u0, v0, width, height of this eye's image in the frame. */
        float[] eyeRect;
        FloatBuffer tanCoords;
        /** Eye image tangents: left, right, bottom, top. */
        float[] imageTan;
        /** Pose mark size in eye texture units (0 = nothing to hide). */
        float markU;
        float markV;
    }

    public VrVideoRenderer(Surface outputSurface, int outputWidth, int outputHeight, Config config) {
        this.outputSurface = outputSurface;
        this.outputWidth = outputWidth;
        this.outputHeight = outputHeight;
        this.config = config;
    }

    /**
     * Starts the GL thread and waits until the decoder surface exists.
     *
     * @throws RuntimeException if EGL/GL setup fails
     */
    public void start() {
        synchronized (lock) {
            if (running) {
                return;
            }
            running = true;
            thread = new Thread(this::run, "VR-Render");
            thread.setPriority(Thread.MAX_PRIORITY);
            thread.start();
            while (decoderSurface == null && startError == null && running) {
                try {
                    lock.wait();
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    break;
                }
            }
            if (startError != null) {
                throw startError;
            }
        }
    }

    /** The surface the video decoder must render into. Valid after {@link #start()}. */
    public Surface getDecoderSurface() {
        synchronized (lock) {
            return decoderSurface;
        }
    }

    /**
     * Where to look up the pose ID of each frame. The VR session starts after the renderer
     * (once the stream is connected), so this is set later; null stops the lookups.
     */
    public void setPoseHistory(PoseHistory history) {
        poseHistory = history;
    }

    /**
     * What the driver renders (bridge RENDER_INFO, protocol v2): eye images, FOV and mark.
     * Any thread; the meshes are rebuilt on the GL thread before the next frame.
     */
    public void setRenderInfo(VrProtocol.RenderInfo info) {
        synchronized (lock) {
            pendingRenderInfo = info;
        }
    }

    /** Pose mark and latency numbers of the last second. */
    public VrFrameStats getFrameStats() {
        return frameStats;
    }

    public void onOutputSizeChanged(int width, int height) {
        synchronized (lock) {
            outputWidth = width;
            outputHeight = height;
            outputSizeChanged = true;
            lock.notifyAll();
        }
    }

    public void stop() {
        Thread t;
        synchronized (lock) {
            running = false;
            lock.notifyAll();
            t = thread;
            thread = null;
        }
        if (t != null) {
            try {
                t.join(2000);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
    }

    @Override
    public void onFrameAvailable(SurfaceTexture st) {
        synchronized (lock) {
            frameAvailable = true;
            lock.notifyAll();
        }
    }

    private void run() {
        try {
            setUpEgl();
            setUpGl();
            buildMeshes(null);
            synchronized (lock) {
                lock.notifyAll();
            }
            LimeLog.info("VR: renderer started, output " + outputWidth + "x" + outputHeight
                    + ", video " + config.videoWidth + "x" + config.videoHeight);
            loop();
        } catch (RuntimeException e) {
            LimeLog.severe("VR: renderer failed: " + e);
            synchronized (lock) {
                startError = e;
                running = false;
                lock.notifyAll();
            }
        } finally {
            tearDown();
            LimeLog.info("VR: renderer stopped after " + framesDrawn + " frames");
        }
    }

    private void loop() {
        while (true) {
            boolean resize;
            synchronized (lock) {
                while (running && !frameAvailable && !outputSizeChanged) {
                    try {
                        lock.wait();
                    } catch (InterruptedException e) {
                        return;
                    }
                }
                if (!running) {
                    return;
                }
                frameAvailable = false;
                resize = outputSizeChanged;
                outputSizeChanged = false;
            }

            if (resize) {
                GLES20.glViewport(0, 0, outputWidth, outputHeight);
            }
            VrProtocol.RenderInfo info;
            synchronized (lock) {
                info = pendingRenderInfo;
                pendingRenderInfo = null;
            }
            if (info != null) {
                buildMeshes(info);
                framePosesExpected = (info.flags & VrProtocol.RENDER_FLAG_FRAME_POSE) != 0;
                markIsFrameIndex = (info.flags & VrProtocol.RENDER_FLAG_MARK_FRAME_INDEX) != 0;
                lastMarkId = -1;
                markMisses = 0;
                LimeLog.info("VR: renderer uses the driver's layout: " + info);
            }
            surfaceTexture.updateTexImage();
            surfaceTexture.getTransformMatrix(texMatrix);
            prepareFrame();
            drawFrame();
            if (!EGL14.eglSwapBuffers(eglDisplay, eglSurface)) {
                int err = EGL14.eglGetError();
                if (err == EGL14.EGL_BAD_SURFACE || err == EGL14.EGL_BAD_NATIVE_WINDOW) {
                    LimeLog.warning("VR: output surface lost");
                    return;
                }
            }
            framesDrawn++;
        }
    }

    /** From drawing to the frame on screen: the swap waits for the next vsync. */
    private long photonDelayUs() {
        return config.refreshHz > 1f ? (long) (1e6f / config.refreshHz) : 16_667L;
    }

    /**
     * Fills {@link #headNow} with the newest sensor rotation, predicted with the gyroscope
     * to when this frame will be on screen (when prediction is on).
     *
     * @return false if no pose was sent yet
     */
    private boolean headNow(PoseHistory history, long nowUs) {
        if (!history.latest(currentPose)) {
            return false;
        }
        System.arraycopy(currentPose.raw, 0, headNow, 0, 4);
        if (config.predict) {
            long ahead = nowUs - currentPose.sensorTimestampUs + photonDelayUs();
            ahead = Math.max(0, Math.min(ahead, MAX_WARP_PREDICTION_US));
            history.prediction().predict(currentPose.raw, ahead / 1e6f, nowUs, headNow);
        }
        return true;
    }

    /** Reads the pose mark, finds the frame's pose and sets {@link #delta} for this frame. */
    private void prepareFrame() {
        Reprojection.identity(delta);
        long nowUs = VrClock.nowUs();
        PoseMark.Result mark = readPoseMark() ? markResult : null;

        boolean found = false;
        boolean stale = false;
        boolean framePoseMissing = false;
        long latencyUs = 0;
        boolean warped = false;
        float warpDeg = 0f;
        PoseHistory history = poseHistory;
        if (mark != null && mark.status == PoseMark.Status.OK && mark.inverted) {
            // The driver draws the mark inverted on odd frames (bridge 0.2.1, mark_alternate)
            markAlternates = true;
        }
        if (markIsFrameIndex) {
            // SteamVR prediction on (bridge 0.2.1+): the mark is the driver frame index and
            // its FRAME_POSE gives the pose and delta. A repeated index is a stale mark; an
            // index without FRAME_POSE is a frame the driver could not match: no warp.
            if (mark != null && mark.status == PoseMark.Status.OK && history != null) {
                stale = mark.poseId == lastMarkId;
                lastMarkId = mark.poseId;
                if (!stale && history.findFrame(mark.poseId, frameEntry)
                        && history.find(frameEntry.poseId, renderedPose)) {
                    found = true;
                    latencyUs = nowUs - renderedPose.sensorTimestampUs;
                    if (config.reproject && headNow(history, nowUs)) {
                        float angle = Reprojection.delta(renderedPose.q, frameEntry.delta,
                                headNow, config.mount, delta);
                        if (angle <= Reprojection.MAX_ANGLE_RAD) {
                            warped = true;
                            warpDeg = (float) Math.toDegrees(angle);
                        } else {
                            Reprojection.identity(delta);
                        }
                    }
                } else if (!stale) {
                    framePoseMissing = true;
                }
            }
        } else if (mark != null && mark.status == PoseMark.Status.OK && history != null
                && history.find(mark.poseId, renderedPose)) {
            // With SteamVR prediction consecutive frames often share a pose ID, each with its
            // own FRAME_POSE delta; the mark's polarity tells the frames apart when the
            // driver alternates it. A frame whose mark repeats the last one in ID and
            // polarity is a stale mark: the encoder kept the mark's macroblocks while the
            // picture changed, and warping with it overshoots then snaps back. Without
            // alternation a repeated ID is only called stale when no prediction is in use.
            boolean sameId = mark.poseId == lastMarkId;
            if (markAlternates) {
                stale = sameId && mark.inverted == lastMarkInverted;
            } else {
                stale = sameId && !framePosesExpected;
            }
            lastMarkId = mark.poseId;
            lastMarkInverted = mark.inverted;

            if (!stale) {
                found = true;
                latencyUs = nowUs - renderedPose.sensorTimestampUs;
                int parity = markAlternates ? (mark.inverted ? 1 : 0) : renderedPose.latestParity;
                boolean hasDelta = renderedPose.hasFrameDelta[parity];
                framePoseMissing = framePosesExpected && !hasDelta;
                float[] frameDelta = hasDelta ? renderedPose.frameDelta[parity] : null;
                // Without its FRAME_POSE the rendered rotation is unknown (SteamVR predicted
                // it): better not to warp than to warp by the prediction
                if (config.reproject && !framePoseMissing && headNow(history, nowUs)) {
                    float angle = Reprojection.delta(renderedPose.q, frameDelta,
                            headNow, config.mount, delta);
                    if (angle <= Reprojection.MAX_ANGLE_RAD) {
                        warped = true;
                        warpDeg = (float) Math.toDegrees(angle);
                    } else {
                        Reprojection.identity(delta);
                    }
                }
            }
        }
        if (found && history != null) {
            // Smoothed sample-to-photon latency: the sender predicts the pose by it
            latencyEmaUs = latencyEmaUs == 0 ? latencyUs : latencyEmaUs + (latencyUs - latencyEmaUs) / 16;
            history.setTargetLatencyUs(latencyEmaUs + photonDelayUs());
        }
        frameStats.onFrame(nowUs, mark, found, latencyUs, warped, warpDeg, stale, framePoseMissing);

        if (nowUs - lastStatsLogUs >= 10_000_000L) {
            lastStatsLogUs = nowUs;
            String summary = frameStats.summary();
            if (!summary.isEmpty()) {
                LimeLog.info(summary);
            }
        }
    }

    /**
     * Samples the 48 mark cells into a 12 x 4 target and decodes them into {@link #markResult}.
     *
     * @return false if the mark was not looked at this frame
     */
    private boolean readPoseMark() {
        if (!markReaderOk || markCellPx <= 0) {
            return false;
        }
        if (markMisses >= MARK_MISSES_BEFORE_BACKOFF && framesDrawn % MARK_BACKOFF_INTERVAL != 0) {
            return false;
        }

        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, markFramebuffer);
        GLES20.glViewport(0, 0, PoseMark.COLS, PoseMark.ROWS);
        GLES20.glUseProgram(markProgram);
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0);
        GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, textureId);
        GLES20.glUniformMatrix4fv(markUTexMatrix, 1, false, texMatrix, 0);
        GLES20.glUniform2f(markUCell, (float) markCellPx / config.videoWidth,
                (float) markCellPx / config.videoHeight);
        GLES20.glEnableVertexAttribArray(markAPosition);
        GLES20.glVertexAttribPointer(markAPosition, 2, GLES20.GL_FLOAT, false, 0, markQuad);
        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4);
        GLES20.glDisableVertexAttribArray(markAPosition);

        markPixels.position(0);
        GLES20.glReadPixels(0, 0, PoseMark.COLS, PoseMark.ROWS, GLES20.GL_RGBA,
                GLES20.GL_UNSIGNED_BYTE, markPixels);
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0);
        GLES20.glViewport(0, 0, outputWidth, outputHeight);

        // Read back rows start at the bottom of the target, which is the last mark row
        for (int y = 0; y < PoseMark.ROWS; y++) {
            int row = PoseMark.ROWS - 1 - y;
            for (int x = 0; x < PoseMark.COLS; x++) {
                markMeans[row * PoseMark.COLS + x] = markPixels.get((y * PoseMark.COLS + x) * 4) & 0xFF;
            }
        }
        PoseMark.decode(markMeans, markResult);
        markMisses = markResult.status == PoseMark.Status.NO_MARK ? markMisses + 1 : 0;
        return true;
    }

    private void drawFrame() {
        GLES20.glClearColor(0, 0, 0, 1);
        GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT);

        GLES20.glUseProgram(program);
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0);
        GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, textureId);
        GLES20.glUniformMatrix4fv(uTexMatrix, 1, false, texMatrix, 0);
        GLES20.glUniformMatrix3fv(uDelta, 1, false, delta, 0);

        // Keep each eye inside its half of the screen
        GLES20.glEnable(GLES20.GL_SCISSOR_TEST);
        for (int i = 0; i < 2; i++) {
            EyeBuffers e = eyes[i];
            int half = outputWidth / 2;
            GLES20.glScissor(i == 0 ? 0 : half, 0, i == 0 ? half : outputWidth - half, outputHeight);
            GLES20.glUniform4f(uEyeRect, e.eyeRect[0], e.eyeRect[1], e.eyeRect[2], e.eyeRect[3]);
            GLES20.glUniform2f(uMarkSize, e.markU, e.markV);
            GLES20.glUniform4f(uImageTan, e.imageTan[0], e.imageTan[1], e.imageTan[2], e.imageTan[3]);

            GLES20.glEnableVertexAttribArray(aPosition);
            GLES20.glVertexAttribPointer(aPosition, 2, GLES20.GL_FLOAT, false, 0, e.positions);
            GLES20.glEnableVertexAttribArray(aTan);
            GLES20.glVertexAttribPointer(aTan, 2, GLES20.GL_FLOAT, false, 0, e.tanCoords);
            GLES20.glDrawElements(GLES20.GL_TRIANGLES, e.indexCount, GLES20.GL_UNSIGNED_SHORT, e.indices);
        }
        GLES20.glDisable(GLES20.GL_SCISSOR_TEST);
    }

    private void setUpEgl() {
        eglDisplay = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY);
        if (eglDisplay == EGL14.EGL_NO_DISPLAY) {
            throw new IllegalStateException("eglGetDisplay failed");
        }
        int[] version = new int[2];
        if (!EGL14.eglInitialize(eglDisplay, version, 0, version, 1)) {
            throw new IllegalStateException("eglInitialize failed");
        }

        int[] attribs = {
                EGL14.EGL_RED_SIZE, 8,
                EGL14.EGL_GREEN_SIZE, 8,
                EGL14.EGL_BLUE_SIZE, 8,
                EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT,
                EGL14.EGL_SURFACE_TYPE, EGL14.EGL_WINDOW_BIT,
                EGL14.EGL_NONE
        };
        EGLConfig[] configs = new EGLConfig[1];
        int[] num = new int[1];
        if (!EGL14.eglChooseConfig(eglDisplay, attribs, 0, configs, 0, 1, num, 0) || num[0] == 0) {
            throw new IllegalStateException("eglChooseConfig failed");
        }

        int[] ctxAttribs = {EGL14.EGL_CONTEXT_CLIENT_VERSION, 2, EGL14.EGL_NONE};
        eglContext = EGL14.eglCreateContext(eglDisplay, configs[0], EGL14.EGL_NO_CONTEXT, ctxAttribs, 0);
        if (eglContext == EGL14.EGL_NO_CONTEXT) {
            throw new IllegalStateException("eglCreateContext failed: " + EGL14.eglGetError());
        }

        eglSurface = EGL14.eglCreateWindowSurface(eglDisplay, configs[0], outputSurface,
                new int[]{EGL14.EGL_NONE}, 0);
        if (eglSurface == EGL14.EGL_NO_SURFACE) {
            throw new IllegalStateException("eglCreateWindowSurface failed: " + EGL14.eglGetError());
        }
        if (!EGL14.eglMakeCurrent(eglDisplay, eglSurface, eglSurface, eglContext)) {
            throw new IllegalStateException("eglMakeCurrent failed: " + EGL14.eglGetError());
        }

        // Sync to vsync: tearing inside a viewer is very visible. The decoder paces frames.
        EGL14.eglSwapInterval(eglDisplay, 1);
    }

    private void setUpGl() {
        program = linkProgram(VERTEX_SHADER, FRAGMENT_SHADER);
        aPosition = GLES20.glGetAttribLocation(program, "aPosition");
        aTan = GLES20.glGetAttribLocation(program, "aTan");
        uTexMatrix = GLES20.glGetUniformLocation(program, "uTexMatrix");
        uEyeRect = GLES20.glGetUniformLocation(program, "uEyeRect");
        uMarkSize = GLES20.glGetUniformLocation(program, "uMarkSize");
        uDelta = GLES20.glGetUniformLocation(program, "uDelta");
        uImageTan = GLES20.glGetUniformLocation(program, "uImageTan");
        int uTexture = GLES20.glGetUniformLocation(program, "uTexture");
        GLES20.glUseProgram(program);
        GLES20.glUniform1i(uTexture, 0);

        int[] tex = new int[1];
        GLES20.glGenTextures(1, tex, 0);
        textureId = tex[0];
        GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, textureId);
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR);
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR);
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE);
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE);

        surfaceTexture = new SurfaceTexture(textureId);
        surfaceTexture.setDefaultBufferSize(config.videoWidth, config.videoHeight);
        surfaceTexture.setOnFrameAvailableListener(this);

        if (config.readPoseMark) {
            setUpMarkReader();
        }

        GLES20.glViewport(0, 0, outputWidth, outputHeight);

        synchronized (lock) {
            decoderSurface = new Surface(surfaceTexture);
        }
    }

    /** Program and 12 x 4 render target for the pose mark. Failure only disables the reader. */
    private void setUpMarkReader() {
        try {
            markProgram = linkProgram(MARK_VERTEX_SHADER, MARK_FRAGMENT_SHADER);
        } catch (RuntimeException e) {
            LimeLog.warning("VR: pose mark reader disabled: " + e.getMessage());
            return;
        }
        markAPosition = GLES20.glGetAttribLocation(markProgram, "aPosition");
        markUTexMatrix = GLES20.glGetUniformLocation(markProgram, "uTexMatrix");
        markUCell = GLES20.glGetUniformLocation(markProgram, "uCell");
        int markTexUnit = GLES20.glGetUniformLocation(markProgram, "uTexture");
        GLES20.glUseProgram(markProgram);
        GLES20.glUniform1i(markTexUnit, 0);
        markQuad = floatBuffer(new float[]{-1f, -1f, 1f, -1f, -1f, 1f, 1f, 1f});

        int[] ids = new int[1];
        GLES20.glGenTextures(1, ids, 0);
        markTexture = ids[0];
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, markTexture);
        GLES20.glTexImage2D(GLES20.GL_TEXTURE_2D, 0, GLES20.GL_RGBA, PoseMark.COLS, PoseMark.ROWS, 0,
                GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, null);
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_NEAREST);
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_NEAREST);
        GLES20.glGenFramebuffers(1, ids, 0);
        markFramebuffer = ids[0];
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, markFramebuffer);
        GLES20.glFramebufferTexture2D(GLES20.GL_FRAMEBUFFER, GLES20.GL_COLOR_ATTACHMENT0,
                GLES20.GL_TEXTURE_2D, markTexture, 0);
        int status = GLES20.glCheckFramebufferStatus(GLES20.GL_FRAMEBUFFER);
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0);
        GLES20.glUseProgram(program);
        if (status != GLES20.GL_FRAMEBUFFER_COMPLETE) {
            LimeLog.warning("VR: pose mark reader disabled: framebuffer status " + status);
            return;
        }
        markReaderOk = true;
    }

    /** (Re)builds both eyes for the frame layout; info is the bridge's RENDER_INFO or null. */
    private void buildMeshes(VrProtocol.RenderInfo info) {
        FrameLayout layout = FrameLayout.compute(config.videoWidth, config.videoHeight,
                config.imageTanLeftEye, info, config.hidePoseMark);
        float[][] imageTan = layout.imageTan;
        markCellPx = layout.markCellPx;
        for (int i = 0; i < 2; i++) {
            DistortionMesh m = new DistortionMesh(i == 0 ? DistortionMesh.Eye.LEFT : DistortionMesh.Eye.RIGHT,
                    config.viewer, config.screenWidthMeters, config.screenHeightMeters, imageTan[i]);
            EyeBuffers e = new EyeBuffers();
            e.positions = floatBuffer(m.positions);
            e.tanCoords = floatBuffer(m.tanCoords);
            e.imageTan = imageTan[i];
            e.indices = ByteBuffer.allocateDirect(m.indices.length * 2).order(ByteOrder.nativeOrder()).asShortBuffer();
            e.indices.put(m.indices).position(0);
            e.indexCount = m.indices.length;
            e.eyeRect = layout.eyeRect[i];
            if (layout.stripGuardV > 0) {
                // Mark strip: hide the blended top rows across the whole width of both eyes
                e.markU = 1f;
                e.markV = layout.stripGuardV;
            } else if (i == 0) {
                e.markU = layout.markHideU;
                e.markV = layout.markHideV;
            }
            eyes[i] = e;
        }
    }

    private void tearDown() {
        Surface ds;
        synchronized (lock) {
            ds = decoderSurface;
            decoderSurface = null;
        }
        if (ds != null) {
            ds.release();
        }
        if (surfaceTexture != null) {
            surfaceTexture.release();
            surfaceTexture = null;
        }
        if (eglDisplay != EGL14.EGL_NO_DISPLAY) {
            EGL14.eglMakeCurrent(eglDisplay, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT);
            if (eglSurface != EGL14.EGL_NO_SURFACE) {
                EGL14.eglDestroySurface(eglDisplay, eglSurface);
            }
            if (eglContext != EGL14.EGL_NO_CONTEXT) {
                EGL14.eglDestroyContext(eglDisplay, eglContext);
            }
            EGL14.eglReleaseThread();
            EGL14.eglTerminate(eglDisplay);
        }
        eglDisplay = EGL14.EGL_NO_DISPLAY;
        eglContext = EGL14.EGL_NO_CONTEXT;
        eglSurface = EGL14.EGL_NO_SURFACE;
    }

    private static FloatBuffer floatBuffer(float[] data) {
        FloatBuffer b = ByteBuffer.allocateDirect(data.length * 4).order(ByteOrder.nativeOrder()).asFloatBuffer();
        b.put(data).position(0);
        return b;
    }

    private static int compileShader(int type, String source) {
        int shader = GLES20.glCreateShader(type);
        GLES20.glShaderSource(shader, source);
        GLES20.glCompileShader(shader);
        int[] ok = new int[1];
        GLES20.glGetShaderiv(shader, GLES20.GL_COMPILE_STATUS, ok, 0);
        if (ok[0] == 0) {
            String log = GLES20.glGetShaderInfoLog(shader);
            GLES20.glDeleteShader(shader);
            throw new IllegalStateException("shader compile failed: " + log);
        }
        return shader;
    }

    private static int linkProgram(String vs, String fs) {
        int v = compileShader(GLES20.GL_VERTEX_SHADER, vs);
        int f = compileShader(GLES20.GL_FRAGMENT_SHADER, fs);
        int p = GLES20.glCreateProgram();
        GLES20.glAttachShader(p, v);
        GLES20.glAttachShader(p, f);
        GLES20.glLinkProgram(p);
        int[] ok = new int[1];
        GLES20.glGetProgramiv(p, GLES20.GL_LINK_STATUS, ok, 0);
        GLES20.glDeleteShader(v);
        GLES20.glDeleteShader(f);
        if (ok[0] == 0) {
            String log = GLES20.glGetProgramInfoLog(p);
            GLES20.glDeleteProgram(p);
            throw new IllegalStateException("program link failed: " + log);
        }
        return p;
    }
}
