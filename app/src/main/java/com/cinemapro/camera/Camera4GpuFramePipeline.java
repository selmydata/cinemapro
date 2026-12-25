package com.cinemapro.camera;

import android.graphics.SurfaceTexture;
import android.opengl.EGL14;
import android.opengl.EGLExt;
import android.opengl.GLES11Ext;
import android.opengl.GLES20;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.Looper;
import android.view.Surface;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.FloatBuffer;

/**
 * Camera4-only OpenGL ES frame processor.
 *
 * A Camera4 capture backend supplies the returned input Surface as a camera output target.
 * Frames are copied from the SurfaceTexture external image into a bounded RGBA texture ring,
 * then rendered to the preview Surface and/or a MediaCodec input Surface.
 *
 * This class deliberately does not own a CameraDevice, MediaCodec, or MediaMuxer. The backend
 * owns those lifecycles and must close its camera session before closing this pipeline.
 */
public final class Camera4GpuFramePipeline implements AutoCloseable {
    public interface FrameTransformProvider {
        float[] getOutputTextureMatrix(long cameraTimestampNs);
    }

    public interface Listener {
        /** Attach this Surface to the Camera4 repeating request as a camera output target. */
        void onInputSurfaceReady(Surface cameraInputSurface);
        void onStatistics(FrameStatistics statistics);
        void onError(String message);
    }

    /** Immutable snapshot; estimatedSkippedFrames is derived from camera timestamps. */
    public static final class FrameStatistics {
        public final long receivedFrames;
        public final long renderedFrames;
        public final long previewFrames;
        public final long encoderSurfaceFrames;
        public final long estimatedSkippedFrames;
        public final long lastCameraTimestampNs;
        public final double renderedFramesPerSecond;
        public final double previewFramesPerSecond;
        public final double encoderSurfaceFramesPerSecond;
        public final int textureBufferCount;

        FrameStatistics(long receivedFrames, long renderedFrames, long previewFrames,
                        long encoderSurfaceFrames, long estimatedSkippedFrames,
                        long lastCameraTimestampNs, double renderedFramesPerSecond,
                        double previewFramesPerSecond, double encoderSurfaceFramesPerSecond,
                        int textureBufferCount) {
            this.receivedFrames = receivedFrames;
            this.renderedFrames = renderedFrames;
            this.previewFrames = previewFrames;
            this.encoderSurfaceFrames = encoderSurfaceFrames;
            this.estimatedSkippedFrames = estimatedSkippedFrames;
            this.lastCameraTimestampNs = lastCameraTimestampNs;
            this.renderedFramesPerSecond = renderedFramesPerSecond;
            this.previewFramesPerSecond = previewFramesPerSecond;
            this.encoderSurfaceFramesPerSecond = encoderSurfaceFramesPerSecond;
            this.textureBufferCount = textureBufferCount;
        }
    }

    private static final int EGL_RECORDABLE_ANDROID = 0x3142;
    private static final int TEXTURE_RING_MAX = 3;
    private static final long TEXTURE_MEMORY_BUDGET_BYTES = 48L * 1024L * 1024L;
    private static final float[] FULLSCREEN_QUAD = {
            -1f, -1f, 0f, 1f,
             1f, -1f, 1f, 1f,
            -1f,  1f, 0f, 0f,
             1f,  1f, 1f, 0f
    };
    private static final float[] IDENTITY_MATRIX = {
            1f, 0f, 0f, 0f,
            0f, 1f, 0f, 0f,
            0f, 0f, 1f, 0f,
            0f, 0f, 0f, 1f
    };
    private static final String VERTEX_SHADER =
            "attribute vec4 aPosition;\n" +
            "attribute vec4 aTexCoord;\n" +
            "uniform mat4 uTexMatrix;\n" +
            "varying vec2 vTexCoord;\n" +
            "void main() { gl_Position = aPosition; " +
            "vec4 tex = uTexMatrix * aTexCoord; vTexCoord = tex.xy / max(abs(tex.w), 0.0001); }";
    private static final String EXTERNAL_FRAGMENT_SHADER =
            "#extension GL_OES_EGL_image_external : require\n" +
            "precision mediump float;\n" +
            "uniform samplerExternalOES uTexture;\n" +
            "varying vec2 vTexCoord;\n" +
            "void main() { gl_FragColor = texture2D(uTexture, vTexCoord); }";
    private static final String TEXTURE_FRAGMENT_SHADER =
            "precision mediump float;\n" +
            "uniform sampler2D uTexture;\n" +
            "varying vec2 vTexCoord;\n" +
            "void main() { gl_FragColor = texture2D(uTexture, vTexCoord); }";

    private final Object stateLock = new Object();
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final Listener listener;

    private HandlerThread glThread;
    private Handler glHandler;
    private volatile boolean closeRequested;
    private volatile int expectedFrameRate;
    private volatile FrameTransformProvider frameTransformProvider;
    private final FloatBuffer vertexBuffer = ByteBuffer.allocateDirect(FULLSCREEN_QUAD.length * 4)
            .order(ByteOrder.nativeOrder()).asFloatBuffer();

    // EGL state. Accessed only on glHandler.
    private android.opengl.EGLDisplay eglDisplay = EGL14.EGL_NO_DISPLAY;
    private android.opengl.EGLContext eglContext = EGL14.EGL_NO_CONTEXT;
    private android.opengl.EGLConfig eglConfig;
    private android.opengl.EGLSurface pbufferSurface = EGL14.EGL_NO_SURFACE;
    private android.opengl.EGLSurface previewEglSurface = EGL14.EGL_NO_SURFACE;
    private android.opengl.EGLSurface encoderEglSurface = EGL14.EGL_NO_SURFACE;
    private boolean previewSwapIntervalConfigured;
    private boolean encoderSwapIntervalConfigured;
    private volatile boolean encoderOutputEnabled;

    private SurfaceTexture cameraTexture;
    private Surface cameraInputSurface;
    private Surface previewOutput;
    private Surface encoderOutput;
    private int cameraTextureId;
    private ProgramInfo externalCopyProgram;
    private ProgramInfo outputProgram;
    private int frameWidth;
    private int frameHeight;
    private FrameSlot[] frameSlots = new FrameSlot[0];
    private int nextFrameSlot;

    private long receivedFrames;
    private long renderedFrames;
    private long previewFrames;
    private long encoderSurfaceFrames;
    private long estimatedSkippedFrames;
    private long lastCameraTimestampNs;
    private long statsWindowStartNs;
    private long statsWindowFrames;
    private long statsWindowPreviewFrames;
    private long statsWindowEncoderFrames;

    private static final class FrameSlot {
        final int textureId;
        final int framebufferId;

        FrameSlot(int textureId, int framebufferId) {
            this.textureId = textureId;
            this.framebufferId = framebufferId;
        }
    }

    private static final class ProgramInfo {
        final int id;
        final int positionLocation;
        final int textureLocation;
        final int matrixLocation;
        final int samplerLocation;

        ProgramInfo(int id, int positionLocation, int textureLocation,
                    int matrixLocation, int samplerLocation) {
            this.id = id;
            this.positionLocation = positionLocation;
            this.textureLocation = textureLocation;
            this.matrixLocation = matrixLocation;
            this.samplerLocation = samplerLocation;
        }
    }

    /**
     * Creates a Camera4 GPU pipeline asynchronously.
     *
     * @param width input frame width in pixels
     * @param height input frame height in pixels
     * @param expectedFps requested camera frame rate used only for drop estimation; it does
     *                    not configure or increase the sensor's capture rate
     * @param previewSurface optional display output
     * @param encoderSurface optional MediaCodec input Surface
     */
    public Camera4GpuFramePipeline(int width, int height, int expectedFps,
                                   Surface previewSurface, Surface encoderSurface,
                                   Listener listener) {
        if (width <= 0 || height <= 0) {
            throw new IllegalArgumentException("Frame dimensions must be positive.");
        }
        if (expectedFps < 0 || expectedFps > 1000) {
            throw new IllegalArgumentException("Expected FPS must be between 0 and 1000.");
        }
        if (!isValid(previewSurface) && !isValid(encoderSurface)) {
            throw new IllegalArgumentException("At least one valid GPU output Surface is required.");
        }
        if (listener == null) throw new IllegalArgumentException("Listener is required.");

        this.frameWidth = width;
        this.frameHeight = height;
        this.expectedFrameRate = expectedFps;
        this.previewOutput = previewSurface;
        this.encoderOutput = encoderSurface;
        this.listener = listener;

        synchronized (stateLock) {
            glThread = new HandlerThread("Camera4GpuFramePipeline");
            glThread.start();
            glHandler = new Handler(glThread.getLooper());
            glHandler.post(this::initializeOnGlThread);
        }
    }

    /** Replaces either output Surface without recreating the camera input Surface. */
    public void setOutputSurfaces(Surface previewSurface, Surface encoderSurface) {
        setOutputSurfaces(previewSurface, encoderSurface, null);
    }

    /**
     * Replaces output Surfaces and invokes the callback on the main thread after EGL has
     * attached them. This is used to start MediaRecorder only after its input Surface is live.
     */
    public void setOutputSurfaces(Surface previewSurface, Surface encoderSurface,
                                  Runnable onReady) {
        encoderOutputEnabled = false;
        if (!isValid(previewSurface) && !isValid(encoderSurface)) {
            notifyError("At least one valid GPU output Surface is required.");
            return;
        }
        Handler handler;
        synchronized (stateLock) {
            if (closeRequested || glHandler == null) {
                notifyError("Camera4 GPU pipeline is not running.");
                return;
            }
            handler = glHandler;
        }
        handler.post(() -> {
            if (eglDisplay == EGL14.EGL_NO_DISPLAY || closeRequested) {
                notifyError("Camera4 GPU pipeline is not initialized.");
                return;
            }
            destroyWindowSurface(previewEglSurface);
            destroyWindowSurface(encoderEglSurface);
            previewEglSurface = EGL14.EGL_NO_SURFACE;
            encoderEglSurface = EGL14.EGL_NO_SURFACE;
            previewSwapIntervalConfigured = false;
            encoderSwapIntervalConfigured = false;
            previewOutput = previewSurface;
            encoderOutput = encoderSurface;
            try {
                previewEglSurface = createWindowSurface(previewOutput);
                encoderEglSurface = createWindowSurface(encoderOutput);
                if (onReady != null) {
                    mainHandler.post(() -> {
                        if (!closeRequested) onReady.run();
                    });
                }
            } catch (RuntimeException e) {
                notifyError("Could not attach Camera4 GPU output: " + e.getMessage());
            }
        });
    }

    /** Enables encoder-surface submissions after the encoder has started successfully. */
    public void setEncoderOutputEnabled(boolean enabled) {
        Handler handler;
        synchronized (stateLock) {
            if (closeRequested || glHandler == null) return;
            handler = glHandler;
        }
        handler.post(() -> encoderOutputEnabled = enabled
                && encoderEglSurface != EGL14.EGL_NO_SURFACE && !closeRequested);
    }

    /** Installs an optional timestamp-aligned output transform provider. */
    public void setFrameTransformProvider(FrameTransformProvider provider) {
        frameTransformProvider = provider;
    }

    /** Updates only the timestamp-based frame-drop estimator. */
    public void setExpectedFrameRate(int fps) {
        if (fps < 0 || fps > 1000) throw new IllegalArgumentException("Invalid expected FPS.");
        synchronized (stateLock) {
            expectedFrameRate = fps;
        }
    }

    private void initializeOnGlThread() {
        try {
            initializeEgl();
            createPrograms();
            createCameraInput();
            createFrameRing();
            previewEglSurface = createWindowSurface(previewOutput);
            encoderEglSurface = createWindowSurface(encoderOutput);
            notifyInputSurfaceReady(cameraInputSurface);
        } catch (Exception e) {
            notifyError("Camera4 GPU initialization failed: " + e.getMessage());
            releaseGlResources();
            quitGlThread();
        }
    }

    private void initializeEgl() {
        eglDisplay = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY);
        if (eglDisplay == EGL14.EGL_NO_DISPLAY) {
            throw new IllegalStateException("EGL display is unavailable.");
        }

        int[] version = new int[2];
        if (!EGL14.eglInitialize(eglDisplay, version, 0, version, 1)) {
            throw eglFailure("eglInitialize");
        }

        int[] configAttributes = {
                EGL14.EGL_RED_SIZE, 8,
                EGL14.EGL_GREEN_SIZE, 8,
                EGL14.EGL_BLUE_SIZE, 8,
                EGL14.EGL_ALPHA_SIZE, 8,
                EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT,
                EGL14.EGL_SURFACE_TYPE, EGL14.EGL_WINDOW_BIT | EGL14.EGL_PBUFFER_BIT,
                EGL_RECORDABLE_ANDROID, 1,
                EGL14.EGL_NONE
        };
        android.opengl.EGLConfig[] configs = new android.opengl.EGLConfig[1];
        int[] count = new int[1];
        if (!EGL14.eglChooseConfig(eglDisplay, configAttributes, 0, configs, 0,
                configs.length, count, 0) || count[0] == 0) {
            throw eglFailure("eglChooseConfig");
        }
        eglConfig = configs[0];

        int[] contextAttributes = {
                EGL14.EGL_CONTEXT_CLIENT_VERSION, 2,
                EGL14.EGL_NONE
        };
        eglContext = EGL14.eglCreateContext(eglDisplay, eglConfig,
                EGL14.EGL_NO_CONTEXT, contextAttributes, 0);
        if (eglContext == EGL14.EGL_NO_CONTEXT) throw eglFailure("eglCreateContext");

        int[] pbufferAttributes = {
                EGL14.EGL_WIDTH, 1,
                EGL14.EGL_HEIGHT, 1,
                EGL14.EGL_NONE
        };
        pbufferSurface = EGL14.eglCreatePbufferSurface(eglDisplay, eglConfig,
                pbufferAttributes, 0);
        if (pbufferSurface == EGL14.EGL_NO_SURFACE) throw eglFailure("eglCreatePbufferSurface");
        makeCurrent(pbufferSurface);

        int[] maxTextureSize = new int[1];
        GLES20.glGetIntegerv(GLES20.GL_MAX_TEXTURE_SIZE, maxTextureSize, 0);
        if (frameWidth > maxTextureSize[0] || frameHeight > maxTextureSize[0]) {
            throw new IllegalArgumentException("Requested frame exceeds GPU texture limit "
                    + maxTextureSize[0] + " px.");
        }
    }

    private void createPrograms() {
        externalCopyProgram = createProgram(VERTEX_SHADER, EXTERNAL_FRAGMENT_SHADER);
        outputProgram = createProgram(VERTEX_SHADER, TEXTURE_FRAGMENT_SHADER);
    }

    private void createCameraInput() {
        int[] textures = new int[1];
        GLES20.glGenTextures(1, textures, 0);
        cameraTextureId = textures[0];
        GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, cameraTextureId);
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES,
                GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR);
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES,
                GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR);
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES,
                GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE);
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES,
                GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE);

        cameraTexture = new SurfaceTexture(cameraTextureId);
        cameraTexture.setDefaultBufferSize(frameWidth, frameHeight);
        cameraTexture.setOnFrameAvailableListener(surfaceTexture ->
                handleCameraFrame(), glHandler);
        cameraInputSurface = new Surface(cameraTexture);
    }

    private void createFrameRing() {
        long bytesPerSlot = Math.max(1L, (long) frameWidth * frameHeight * 4L);
        int slotCount = (int) Math.max(1L,
                Math.min(TEXTURE_RING_MAX, TEXTURE_MEMORY_BUDGET_BYTES / bytesPerSlot));
        frameSlots = new FrameSlot[slotCount];

        for (int i = 0; i < slotCount; i++) {
            int[] texture = new int[1];
            int[] framebuffer = new int[1];
            GLES20.glGenTextures(1, texture, 0);
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, texture[0]);
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D,
                    GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR);
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D,
                    GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR);
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D,
                    GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE);
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D,
                    GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE);
            GLES20.glTexImage2D(GLES20.GL_TEXTURE_2D, 0, GLES20.GL_RGBA,
                    frameWidth, frameHeight, 0, GLES20.GL_RGBA,
                    GLES20.GL_UNSIGNED_BYTE, null);

            GLES20.glGenFramebuffers(1, framebuffer, 0);
            GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, framebuffer[0]);
            GLES20.glFramebufferTexture2D(GLES20.GL_FRAMEBUFFER,
                    GLES20.GL_COLOR_ATTACHMENT0, GLES20.GL_TEXTURE_2D, texture[0], 0);
            frameSlots[i] = new FrameSlot(texture[0], framebuffer[0]);
            int status = GLES20.glCheckFramebufferStatus(GLES20.GL_FRAMEBUFFER);
            if (status != GLES20.GL_FRAMEBUFFER_COMPLETE) {
                throw new IllegalStateException("GPU frame buffer is incomplete: 0x"
                        + Integer.toHexString(status));
            }
        }
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0);
        checkGl("creating GPU frame ring");
    }

    private android.opengl.EGLSurface createWindowSurface(Surface surface) {
        if (!isValid(surface)) return EGL14.EGL_NO_SURFACE;
        android.opengl.EGLSurface result = EGL14.eglCreateWindowSurface(
                eglDisplay, eglConfig, surface, new int[]{EGL14.EGL_NONE}, 0);
        if (result == EGL14.EGL_NO_SURFACE) throw eglFailure("eglCreateWindowSurface");
        return result;
    }

    private void handleCameraFrame() {
        if (cameraTexture == null || closeRequested) return;
        try {
            makeCurrent(pbufferSurface);
            cameraTexture.updateTexImage();
            long timestampNs = cameraTexture.getTimestamp();
            accountForInputTimestamp(timestampNs);

            FrameSlot slot = frameSlots[nextFrameSlot];
            nextFrameSlot = (nextFrameSlot + 1) % frameSlots.length;
            float[] textureMatrix = new float[16];
            cameraTexture.getTransformMatrix(textureMatrix);

            GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, slot.framebufferId);
            GLES20.glViewport(0, 0, frameWidth, frameHeight);
            draw(externalCopyProgram, GLES11Ext.GL_TEXTURE_EXTERNAL_OES,
                    cameraTextureId, textureMatrix);
            GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0);

            float[] outputTextureMatrix = IDENTITY_MATRIX;
            FrameTransformProvider transformProvider = frameTransformProvider;
            if (transformProvider != null) {
                float[] supplied = transformProvider.getOutputTextureMatrix(timestampNs);
                if (supplied != null && supplied.length == 16) outputTextureMatrix = supplied;
            }

            boolean previewRendered = false;
            boolean encoderRendered = false;
            if (previewEglSurface != EGL14.EGL_NO_SURFACE) {
                previewRendered = renderToSurface(previewEglSurface, slot, false, timestampNs,
                        outputTextureMatrix);
            }
            if (encoderOutputEnabled && encoderEglSurface != EGL14.EGL_NO_SURFACE) {
                encoderRendered = renderToSurface(encoderEglSurface, slot, true, timestampNs,
                        outputTextureMatrix);
            }
            makeCurrent(pbufferSurface);

            receivedFrames++;
            if (previewRendered) {
                previewFrames++;
                statsWindowPreviewFrames++;
            }
            if (encoderRendered) {
                encoderSurfaceFrames++;
                statsWindowEncoderFrames++;
            }
            if (previewRendered || encoderRendered) {
                renderedFrames++;
                statsWindowFrames++;
            }
            dispatchStatisticsIfDue();
            checkGl("processing camera frame");
        } catch (Exception e) {
            notifyError("Camera4 GPU frame processing failed: " + e.getMessage());
        }
    }

    private boolean renderToSurface(android.opengl.EGLSurface target, FrameSlot slot,
                                     boolean encoder, long timestampNs,
                                     float[] outputTextureMatrix) {
        if (!EGL14.eglMakeCurrent(eglDisplay, target, target, eglContext)) {
            notifyError(eglFailure("eglMakeCurrent(output)").getMessage());
            return false;
        }
        boolean intervalConfigured = encoder
                ? encoderSwapIntervalConfigured : previewSwapIntervalConfigured;
        if (!intervalConfigured) {
            boolean unthrottled = EGL14.eglSwapInterval(eglDisplay, 0);
            if (encoder) encoderSwapIntervalConfigured = true;
            else previewSwapIntervalConfigured = true;
            if (!unthrottled) {
                notifyError("Camera4 EGL could not disable output vsync pacing; high-FPS output may be limited.");
            }
        }

        int[] width = new int[1];
        int[] height = new int[1];
        if (!EGL14.eglQuerySurface(eglDisplay, target, EGL14.EGL_WIDTH, width, 0)
                || !EGL14.eglQuerySurface(eglDisplay, target, EGL14.EGL_HEIGHT, height, 0)) {
            notifyError(eglFailure("eglQuerySurface").getMessage());
            return false;
        }

        GLES20.glViewport(0, 0, width[0], height[0]);
        draw(outputProgram, GLES20.GL_TEXTURE_2D, slot.textureId, outputTextureMatrix);
        if (encoder && timestampNs > 0L
                && !EGLExt.eglPresentationTimeANDROID(eglDisplay, target, timestampNs)) {
            notifyError(eglFailure("eglPresentationTimeANDROID").getMessage());
            return false;
        }
        if (!EGL14.eglSwapBuffers(eglDisplay, target)) {
            notifyError(eglFailure("eglSwapBuffers").getMessage());
            return false;
        }
        return true;
    }

    private void draw(ProgramInfo program, int textureTarget, int textureId,
                      float[] textureMatrix) {
        GLES20.glUseProgram(program.id);
        FloatBuffer vertices = vertexBuffer;
        vertices.clear();
        vertices.put(FULLSCREEN_QUAD).position(0);

        vertices.position(0);
        GLES20.glEnableVertexAttribArray(program.positionLocation);
        GLES20.glVertexAttribPointer(program.positionLocation, 2, GLES20.GL_FLOAT,
                false, 4 * 4, vertices);
        vertices.position(2);
        GLES20.glEnableVertexAttribArray(program.textureLocation);
        GLES20.glVertexAttribPointer(program.textureLocation, 2, GLES20.GL_FLOAT,
                false, 4 * 4, vertices);

        GLES20.glUniformMatrix4fv(program.matrixLocation, 1, false, textureMatrix, 0);
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0);
        GLES20.glBindTexture(textureTarget, textureId);
        GLES20.glUniform1i(program.samplerLocation, 0);
        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4);

        GLES20.glDisableVertexAttribArray(program.positionLocation);
        GLES20.glDisableVertexAttribArray(program.textureLocation);
        GLES20.glBindTexture(textureTarget, 0);
    }

    private void accountForInputTimestamp(long timestampNs) {
        if (timestampNs > 0L && lastCameraTimestampNs > 0L) {
            int fps;
            synchronized (stateLock) {
                fps = expectedFrameRate;
            }
            if (fps > 0) {
                long intervalNs = 1_000_000_000L / fps;
                long deltaNs = timestampNs - lastCameraTimestampNs;
                if (deltaNs > 0L && intervalNs > 0L) {
                    long intervals = Math.round((double) deltaNs / intervalNs);
                    if (intervals > 1L && intervals < 1000L) {
                        estimatedSkippedFrames += intervals - 1L;
                    }
                }
            }
        }
        if (timestampNs > 0L) lastCameraTimestampNs = timestampNs;
    }

    private void dispatchStatisticsIfDue() {
        long nowNs = System.nanoTime();
        if (statsWindowStartNs == 0L) statsWindowStartNs = nowNs;
        if (statsWindowFrames < 30L && nowNs - statsWindowStartNs < 1_000_000_000L) {
            return;
        }
        long windowDurationNs = Math.max(1L, nowNs - statsWindowStartNs);
        double fps = statsWindowFrames * 1_000_000_000.0 / windowDurationNs;
        double previewFps = statsWindowPreviewFrames * 1_000_000_000.0 / windowDurationNs;
        double encoderFps = statsWindowEncoderFrames * 1_000_000_000.0 / windowDurationNs;
        FrameStatistics statistics = new FrameStatistics(receivedFrames, renderedFrames,
                previewFrames, encoderSurfaceFrames, estimatedSkippedFrames,
                lastCameraTimestampNs, fps, previewFps, encoderFps, frameSlots.length);
        statsWindowFrames = 0L;
        statsWindowPreviewFrames = 0L;
        statsWindowEncoderFrames = 0L;
        statsWindowStartNs = nowNs;
        mainHandler.post(() -> {
            if (!closeRequested) listener.onStatistics(statistics);
        });
    }

    private void makeCurrent(android.opengl.EGLSurface surface) {
        if (surface == EGL14.EGL_NO_SURFACE
                || !EGL14.eglMakeCurrent(eglDisplay, surface, surface, eglContext)) {
            throw eglFailure("eglMakeCurrent");
        }
    }

    private static ProgramInfo createProgram(String vertexSource, String fragmentSource) {
        int vertex = compileShader(GLES20.GL_VERTEX_SHADER, vertexSource);
        int fragment = compileShader(GLES20.GL_FRAGMENT_SHADER, fragmentSource);
        int program = GLES20.glCreateProgram();
        if (program == 0) throw new IllegalStateException("Could not create GLES program.");
        GLES20.glAttachShader(program, vertex);
        GLES20.glAttachShader(program, fragment);
        GLES20.glLinkProgram(program);
        int[] status = new int[1];
        GLES20.glGetProgramiv(program, GLES20.GL_LINK_STATUS, status, 0);
        GLES20.glDeleteShader(vertex);
        GLES20.glDeleteShader(fragment);
        if (status[0] == 0) {
            String log = GLES20.glGetProgramInfoLog(program);
            GLES20.glDeleteProgram(program);
            throw new IllegalStateException("GLES program link failed: " + log);
        }
        int position = GLES20.glGetAttribLocation(program, "aPosition");
        int texture = GLES20.glGetAttribLocation(program, "aTexCoord");
        int matrix = GLES20.glGetUniformLocation(program, "uTexMatrix");
        int sampler = GLES20.glGetUniformLocation(program, "uTexture");
        if (position < 0 || texture < 0 || matrix < 0 || sampler < 0) {
            GLES20.glDeleteProgram(program);
            throw new IllegalStateException("Required GLES shader input was optimized out.");
        }
        return new ProgramInfo(program, position, texture, matrix, sampler);
    }

    private static int compileShader(int type, String source) {
        int shader = GLES20.glCreateShader(type);
        if (shader == 0) throw new IllegalStateException("Could not create GLES shader.");
        GLES20.glShaderSource(shader, source);
        GLES20.glCompileShader(shader);
        int[] status = new int[1];
        GLES20.glGetShaderiv(shader, GLES20.GL_COMPILE_STATUS, status, 0);
        if (status[0] == 0) {
            String log = GLES20.glGetShaderInfoLog(shader);
            GLES20.glDeleteShader(shader);
            throw new IllegalStateException("GLES shader compile failed: " + log);
        }
        return shader;
    }

    private static void checkGl(String operation) {
        int error = GLES20.glGetError();
        if (error != GLES20.GL_NO_ERROR) {
            throw new IllegalStateException(operation + " failed with GL error 0x"
                    + Integer.toHexString(error));
        }
    }

    private static RuntimeException eglFailure(String operation) {
        return new IllegalStateException(operation + " failed with EGL error 0x"
                + Integer.toHexString(EGL14.eglGetError()));
    }

    private void destroyWindowSurface(android.opengl.EGLSurface surface) {
        if (surface != null && surface != EGL14.EGL_NO_SURFACE
                && eglDisplay != EGL14.EGL_NO_DISPLAY) {
            EGL14.eglDestroySurface(eglDisplay, surface);
        }
    }

    private void releaseGlResources() {
        if (eglDisplay != EGL14.EGL_NO_DISPLAY
                && eglContext != EGL14.EGL_NO_CONTEXT
                && pbufferSurface != EGL14.EGL_NO_SURFACE) {
            EGL14.eglMakeCurrent(eglDisplay, pbufferSurface, pbufferSurface, eglContext);
        }

        destroyWindowSurface(previewEglSurface);
        destroyWindowSurface(encoderEglSurface);
        previewEglSurface = EGL14.EGL_NO_SURFACE;
        encoderEglSurface = EGL14.EGL_NO_SURFACE;

        if (frameSlots != null && frameSlots.length > 0) {
            int[] textures = new int[frameSlots.length];
            int[] framebuffers = new int[frameSlots.length];
            for (int i = 0; i < frameSlots.length; i++) {
                if (frameSlots[i] != null) {
                    textures[i] = frameSlots[i].textureId;
                    framebuffers[i] = frameSlots[i].framebufferId;
                }
            }
            GLES20.glDeleteTextures(textures.length, textures, 0);
            GLES20.glDeleteFramebuffers(framebuffers.length, framebuffers, 0);
            frameSlots = new FrameSlot[0];
        }
        if (cameraTextureId != 0) {
            GLES20.glDeleteTextures(1, new int[]{cameraTextureId}, 0);
            cameraTextureId = 0;
        }
        if (externalCopyProgram != null) {
            GLES20.glDeleteProgram(externalCopyProgram.id);
            externalCopyProgram = null;
        }
        if (outputProgram != null) {
            GLES20.glDeleteProgram(outputProgram.id);
            outputProgram = null;
        }

        if (cameraInputSurface != null) {
            cameraInputSurface.release();
            cameraInputSurface = null;
        }
        if (cameraTexture != null) {
            cameraTexture.setOnFrameAvailableListener(null);
            cameraTexture.release();
            cameraTexture = null;
        }
        if (eglDisplay != EGL14.EGL_NO_DISPLAY) {
            if (eglContext != EGL14.EGL_NO_CONTEXT) {
                EGL14.eglMakeCurrent(eglDisplay, EGL14.EGL_NO_SURFACE,
                        EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT);
            }
            if (pbufferSurface != EGL14.EGL_NO_SURFACE) {
                EGL14.eglDestroySurface(eglDisplay, pbufferSurface);
                pbufferSurface = EGL14.EGL_NO_SURFACE;
            }
            if (eglContext != EGL14.EGL_NO_CONTEXT) {
                EGL14.eglDestroyContext(eglDisplay, eglContext);
                eglContext = EGL14.EGL_NO_CONTEXT;
            }
            EGL14.eglTerminate(eglDisplay);
            eglDisplay = EGL14.EGL_NO_DISPLAY;
        }
    }

    @Override public void close() {
        Handler handler;
        synchronized (stateLock) {
            if (closeRequested) return;
            closeRequested = true;
            handler = glHandler;
        }
        if (handler == null) {
            quitGlThread();
            return;
        }
        handler.post(() -> {
            releaseGlResources();
            quitGlThread();
        });
    }

    private void quitGlThread() {
        HandlerThread thread;
        synchronized (stateLock) {
            thread = glThread;
            glHandler = null;
            glThread = null;
        }
        if (thread != null) thread.quitSafely();
    }

    private void notifyInputSurfaceReady(Surface surface) {
        mainHandler.post(() -> {
            if (!closeRequested && surface != null && surface.isValid()) {
                listener.onInputSurfaceReady(surface);
            }
        });
    }

    private void notifyError(String message) {
        mainHandler.post(() -> {
            if (!closeRequested) listener.onError(message);
        });
    }

    private static boolean isValid(Surface surface) {
        return surface != null && surface.isValid();
    }
}
