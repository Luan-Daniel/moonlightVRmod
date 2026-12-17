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
 * <p>Uses OpenGL ES 2.0 so it runs everywhere the rest of the app does. Reprojection (C3)
 * will hook into {@link #drawFrame} with a rotation per frame.</p>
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
    }

    /**
     * Pose mark size on the PC, in pixels of the eye image: 12 x 4 cells of 16 px. The PC
     * display is assumed to be at least the stream resolution, so the mark is never bigger
     * than this in the decoded video. Half a cell of margin covers encoder blur at its edge.
     */
    static final int POSE_MARK_WIDTH_PX = 12 * 16 + 8;
    static final int POSE_MARK_HEIGHT_PX = 4 * 16 + 8;

    private static final String VERTEX_SHADER =
            "attribute vec2 aPosition;\n" +
            "attribute vec2 aTexCoord;\n" +
            "varying vec2 vTexCoord;\n" +
            "void main() {\n" +
            "  vTexCoord = aTexCoord;\n" +
            "  gl_Position = vec4(aPosition, 0.0, 1.0);\n" +
            "}\n";

    // The eye image is one half of the SBS frame: x is squeezed and offset per eye, then the
    // SurfaceTexture transform maps it to the real texture (which may be cropped or flipped).
    private static final String FRAGMENT_SHADER =
            "#extension GL_OES_EGL_image_external : require\n" +
            "precision mediump float;\n" +
            "uniform samplerExternalOES uTexture;\n" +
            "uniform mat4 uTexMatrix;\n" +
            "uniform float uEyeOffset;\n" +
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
            "    vec2 uv = vec2(eye.x * 0.5 + uEyeOffset, eye.y);\n" +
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
    private int aTexCoord;
    private int uTexMatrix;
    private int uEyeOffset;
    private int uMarkSize;
    private int textureId;
    private final float[] texMatrix = new float[16];

    private final EyeBuffers[] eyes = new EyeBuffers[2];

    private long framesDrawn;

    private static final class EyeBuffers {
        FloatBuffer positions;
        FloatBuffer texCoords;
        ShortBuffer indices;
        int indexCount;
        float texOffset;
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
            buildMeshes();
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
            surfaceTexture.updateTexImage();
            surfaceTexture.getTransformMatrix(texMatrix);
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

    private void drawFrame() {
        GLES20.glClearColor(0, 0, 0, 1);
        GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT);

        GLES20.glUseProgram(program);
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0);
        GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, textureId);
        GLES20.glUniformMatrix4fv(uTexMatrix, 1, false, texMatrix, 0);

        // Keep each eye inside its half of the screen
        GLES20.glEnable(GLES20.GL_SCISSOR_TEST);
        for (int i = 0; i < 2; i++) {
            EyeBuffers e = eyes[i];
            int half = outputWidth / 2;
            GLES20.glScissor(i == 0 ? 0 : half, 0, i == 0 ? half : outputWidth - half, outputHeight);
            GLES20.glUniform1f(uEyeOffset, e.texOffset);
            GLES20.glUniform2f(uMarkSize, e.markU, e.markV);

            GLES20.glEnableVertexAttribArray(aPosition);
            GLES20.glVertexAttribPointer(aPosition, 2, GLES20.GL_FLOAT, false, 0, e.positions);
            GLES20.glEnableVertexAttribArray(aTexCoord);
            GLES20.glVertexAttribPointer(aTexCoord, 2, GLES20.GL_FLOAT, false, 0, e.texCoords);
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
        aTexCoord = GLES20.glGetAttribLocation(program, "aTexCoord");
        uTexMatrix = GLES20.glGetUniformLocation(program, "uTexMatrix");
        uEyeOffset = GLES20.glGetUniformLocation(program, "uEyeOffset");
        uMarkSize = GLES20.glGetUniformLocation(program, "uMarkSize");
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

        GLES20.glViewport(0, 0, outputWidth, outputHeight);

        synchronized (lock) {
            decoderSurface = new Surface(surfaceTexture);
        }
    }

    private void buildMeshes() {
        float[] l = config.imageTanLeftEye;
        float[][] imageTan = {l, new float[]{l[1], l[0], l[2], l[3]}};
        for (int i = 0; i < 2; i++) {
            DistortionMesh m = new DistortionMesh(i == 0 ? DistortionMesh.Eye.LEFT : DistortionMesh.Eye.RIGHT,
                    config.viewer, config.screenWidthMeters, config.screenHeightMeters, imageTan[i]);
            EyeBuffers e = new EyeBuffers();
            e.positions = floatBuffer(m.positions);
            e.texCoords = floatBuffer(m.texCoords);
            e.indices = ByteBuffer.allocateDirect(m.indices.length * 2).order(ByteOrder.nativeOrder()).asShortBuffer();
            e.indices.put(m.indices).position(0);
            e.indexCount = m.indices.length;
            e.texOffset = i == 0 ? 0f : 0.5f;
            if (i == 0 && config.hidePoseMark) {
                float[] mark = poseMarkSize(config.videoWidth, config.videoHeight);
                e.markU = mark[0];
                e.markV = mark[1];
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

    /** Pose mark size as a fraction of the left eye image (u, v), clamped to the image. */
    static float[] poseMarkSize(int videoWidth, int videoHeight) {
        if (videoWidth <= 1 || videoHeight <= 0) {
            return new float[]{0f, 0f};
        }
        float eyeWidth = videoWidth / 2f;
        return new float[]{
                Math.min(1f, POSE_MARK_WIDTH_PX / eyeWidth),
                Math.min(1f, POSE_MARK_HEIGHT_PX / (float) videoHeight)};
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
