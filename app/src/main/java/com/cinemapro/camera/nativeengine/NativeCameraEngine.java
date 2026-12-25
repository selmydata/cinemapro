package com.cinemapro.camera.nativeengine;

import android.os.Build;

/**
 * Optional JNI boundary for the Rust/Android NDK camera engine.
 *
 * The Java Camera2 implementation remains the production fallback. This class
 * only loads the native backend when explicitly queried; it never takes camera
 * ownership away from CameraController.
 */
public final class NativeCameraEngine {
    private static final int MIN_NATIVE_API = 29;
    private static final String LIBRARY_NAME = "cinemapro_camera_engine";

    private static volatile boolean loadAttempted;
    private static volatile boolean loaded;
    private static volatile String loadFailure;

    private NativeCameraEngine() {
    }

    public static boolean isAvailable() {
        return ensureLoaded();
    }

    public static String getAvailabilityMessage() {
        if (Build.VERSION.SDK_INT < MIN_NATIVE_API) {
            return "Rust NDK camera backend requires Android 10 (API 29) or newer; Java Camera2 remains available.";
        }
        if (ensureLoaded()) {
            return "Rust NDK camera backend loaded.";
        }
        return "Rust NDK camera backend unavailable: " + loadFailure
                + ". Java Camera2 remains available.";
    }

    public static String getEngineVersion() {
        return ensureLoaded() ? nativeEngineVersion() : null;
    }

    /**
     * Returns a JSON inventory of devices visible through ACameraManager.
     * Physical IDs are listed as members of logical cameras, not as standalone
     * devices. A null result means the native library could not be loaded.
     */
    public static String enumerateCameraTopology() {
        return ensureLoaded() ? nativeEnumerateCameraTopology() : null;
    }

    private static synchronized boolean ensureLoaded() {
        if (loadAttempted) {
            return loaded;
        }
        loadAttempted = true;

        if (Build.VERSION.SDK_INT < MIN_NATIVE_API) {
            loadFailure = "unsupported Android API level " + Build.VERSION.SDK_INT;
            return false;
        }

        try {
            System.loadLibrary(LIBRARY_NAME);
            loaded = true;
        } catch (LinkageError | SecurityException error) {
            loadFailure = error.getClass().getSimpleName() + ": " + error.getMessage();
        }
        return loaded;
    }

    private static native String nativeEngineVersion();

    private static native String nativeEnumerateCameraTopology();
}
