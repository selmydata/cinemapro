package com.cinemapro.camera;

import android.util.Range;
import android.util.Size;
import android.view.SurfaceHolder;

import java.util.List;

/**
 * App-facing camera engine.
 *
 * The engine owns one backend instance. Engines must not share backend/session state.
 */
public abstract class CameraEngine implements CameraBackend {
    private final CameraBackend backend;

    protected CameraEngine(CameraBackend backend) {
        if (backend == null) throw new IllegalArgumentException("Camera backend is required");
        this.backend = backend;
    }

    public abstract String getEngineId();
    public abstract String getDisplayName();
    public abstract boolean isExperimental();

    @Override public final void open(SurfaceHolder holder, String preferredCameraId,
                                     Listener callback) {
        backend.open(holder, preferredCameraId, callback);
    }

    @Override public final void close() { backend.close(); }
    @Override public final void close(Runnable onClosed) { backend.close(onClosed); }
    @Override public final List<String> getAvailableLensIds() { return backend.getAvailableLensIds(); }
    @Override public final String getCurrentCameraId() { return backend.getCurrentCameraId(); }
    @Override public final String getCurrentLensLabel() { return backend.getCurrentLensLabel(); }
    @Override public final String getLensLabel(String id) { return backend.getLensLabel(id); }
    @Override public final String getLensDetails(String id) { return backend.getLensDetails(id); }
    @Override public final double getSensorAspectRatio() { return backend.getSensorAspectRatio(); }
    @Override public final boolean switchCamera(String nextCameraId) { return backend.switchCamera(nextCameraId); }

    @Override public final List<Size> getSupportedVideoSizes() { return backend.getSupportedVideoSizes(); }
    @Override public final Size getDefaultVideoSize() { return backend.getDefaultVideoSize(); }
    @Override public final Size findVideoSize(String value) { return backend.findVideoSize(value); }
    @Override public final List<Integer> getSupportedFrameRates(Size size) { return backend.getSupportedFrameRates(size); }
    @Override public final int getMaxFrameRate(Size size) { return backend.getMaxFrameRate(size); }
    @Override public final boolean setVideoMode(Size size, int fps) { return backend.setVideoMode(size, fps); }
    @Override public final Size getSelectedVideoSize() { return backend.getSelectedVideoSize(); }
    @Override public final int getSelectedFrameRate() { return backend.getSelectedFrameRate(); }

    @Override public final boolean isRecording() { return backend.isRecording(); }
    @Override public final boolean isCaptureSessionReady() { return backend.isCaptureSessionReady(); }
    @Override public final boolean supportsManualIso() { return backend.supportsManualIso(); }
    @Override public final boolean supportsManualExposure() { return backend.supportsManualExposure(); }
    @Override public final Range<Integer> isoRange() { return backend.isoRange(); }
    @Override public final Range<Long> exposureRange() { return backend.exposureRange(); }
    @Override public final int[] supportedAwbModes() { return backend.supportedAwbModes(); }
    @Override public final int[] supportedEffectModes() { return backend.supportedEffectModes(); }
    @Override public final boolean supportsManualFocus() { return backend.supportsManualFocus(); }
    @Override public final float minimumFocusDistance() { return backend.minimumFocusDistance(); }

    @Override public final void setManualFocus(boolean enabled, float distanceDiopters) {
        backend.setManualFocus(enabled, distanceDiopters);
    }
    @Override public final void setColorEffectMode(int mode) { backend.setColorEffectMode(mode); }
    @Override public final void setManualIso(boolean enabled, int value) { backend.setManualIso(enabled, value); }
    @Override public final void setManualExposure(boolean enabled, long valueNs) {
        backend.setManualExposure(enabled, valueNs);
    }
    @Override public final void setWhiteBalanceMode(int mode) { backend.setWhiteBalanceMode(mode); }
    @Override public final void onPreviewSurfaceChanged(int width, int height) {
        backend.onPreviewSurfaceChanged(width, height);
    }

    @Override public final void captureStill() { backend.captureStill(); }
    @Override public final void startRecording(boolean withAudio) { backend.startRecording(withAudio); }
    @Override public final void stopRecording() { backend.stopRecording(); }
    @Override public final boolean isGyroStabilizationAvailable() {
        return backend.isGyroStabilizationAvailable();
    }
    @Override public final boolean isGyroStabilizationEnabled() {
        return backend.isGyroStabilizationEnabled();
    }
    @Override public final void setGyroStabilizationEnabled(boolean enabled) {
        backend.setGyroStabilizationEnabled(enabled);
    }
    @Override public final String getCamera4Diagnostics() {
        return backend.getCamera4Diagnostics();
    }
}
