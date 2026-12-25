package com.cinemapro.camera;

import android.util.Range;
import android.util.Size;
import android.view.SurfaceHolder;

import java.util.List;

/**
 * Low-level capture backend contract shared by the Camera2 and Camera4 engines.
 *
 * Implementations own their camera device, capture session, and recording state.
 */
public interface CameraBackend {
    interface Listener {
        void onReady();
        void onError(String message);
        void onRecordingStarted();
        void onRecordingStopped(String savedLocation);
        void onImageCaptured(String savedLocation);
        void onImageCaptureError(String message);
    }

    void open(SurfaceHolder holder, String preferredCameraId, Listener callback);
    void close();
    default void close(Runnable onClosed) {
        close();
        if (onClosed != null) onClosed.run();
    }

    List<String> getAvailableLensIds();
    String getCurrentCameraId();
    String getCurrentLensLabel();
    String getLensLabel(String id);
    String getLensDetails(String id);
    double getSensorAspectRatio();
    boolean switchCamera(String nextCameraId);

    List<Size> getSupportedVideoSizes();
    Size getDefaultVideoSize();
    Size findVideoSize(String value);
    List<Integer> getSupportedFrameRates(Size size);
    int getMaxFrameRate(Size size);
    boolean setVideoMode(Size size, int fps);
    Size getSelectedVideoSize();
    int getSelectedFrameRate();

    boolean isRecording();
    boolean isCaptureSessionReady();
    boolean supportsManualIso();
    boolean supportsManualExposure();
    Range<Integer> isoRange();
    Range<Long> exposureRange();
    int[] supportedAwbModes();
    int[] supportedEffectModes();
    boolean supportsManualFocus();
    float minimumFocusDistance();

    void setManualFocus(boolean enabled, float distanceDiopters);
    void setColorEffectMode(int mode);
    void setManualIso(boolean enabled, int value);
    void setManualExposure(boolean enabled, long valueNs);
    void setWhiteBalanceMode(int mode);
    void onPreviewSurfaceChanged(int width, int height);

    void captureStill();
    void startRecording(boolean withAudio);
    void stopRecording();

    /** Optional processing controls; unsupported engines return false and ignore changes. */
    default boolean isGyroStabilizationAvailable() { return false; }
    default boolean isGyroStabilizationEnabled() { return false; }
    default void setGyroStabilizationEnabled(boolean enabled) { }
    default String getCamera4Diagnostics() { return "Camera4 diagnostics are unavailable."; }
}
