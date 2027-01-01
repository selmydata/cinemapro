package com.cinemapro.camera;

import android.content.Context;
import android.util.Range;
import android.util.Size;
import android.view.SurfaceHolder;

import java.util.List;

/** Public Camera2 API facade; implementation is split into feature-specific classes. */
public final class CameraController {
    public interface Listener {
        void onReady();
        void onError(String message);
        void onRecordingStarted();
        void onRecordingStopped(String savedLocation);
        void onImageCaptured(String savedLocation);
        void onImageCaptureError(String message);
    }

    private final CameraControllerEngine engine;

    public CameraController(Context context) {
        engine = new CameraControllerEngine(context);
    }

    public void open(SurfaceHolder holder, Listener callback) {
        open(holder, null, callback);
    }

    public void open(SurfaceHolder holder, String preferredCameraId, Listener callback) {
        engine.open(holder, preferredCameraId, callback);
    }

    public List<String> getAvailableLensIds() { return engine.lensCatalog.getAvailableLensIds(); }
    public String getCurrentCameraId() { return engine.state.cameraId; }
    public String getCurrentLensLabel() { return getLensLabel(engine.state.cameraId); }
    public String getLensLabel(String id) { return engine.lensCatalog.getLensLabel(id); }
    public String getLensDetails(String id) { return engine.lensCatalog.getLensDetails(id); }
    public double getSensorAspectRatio() {
        return engine.lensCatalog.getSensorAspectRatio(engine.state.characteristics);
    }

    public boolean switchCamera(String nextCameraId) {
        return engine.deviceLifecycle.switchCamera(nextCameraId);
    }

    public List<Size> getSupportedVideoSizes() {
        return engine.videoModeController.getSupportedVideoSizes();
    }
    public Size getDefaultVideoSize() { return engine.videoModeController.getDefaultVideoSize(); }
    public Size findVideoSize(String value) { return engine.videoModeController.findVideoSize(value); }
    public static String formatSize(Size size) { return CameraVideoModeFormatter.formatSize(size); }
    public static String formatResolutionLabel(Size size) {
        return CameraVideoModeFormatter.formatResolutionLabel(size);
    }
    public List<Integer> getSupportedFrameRates(Size size) {
        return engine.videoModeController.getSupportedFrameRates(size);
    }
    public int getMaxFrameRate(Size size) { return engine.videoModeController.getMaxFrameRate(size); }
    public boolean setVideoMode(Size size, int fps) {
        return engine.videoModeController.setVideoMode(size, fps);
    }
    public Size getSelectedVideoSize() { return engine.state.selectedSize; }
    public int getSelectedFrameRate() { return engine.state.selectedFps; }

    public boolean isRecording() { return engine.isRecording(); }
    public boolean isCaptureSessionReady() { return engine.isCaptureSessionReady(); }

    public boolean supportsManualIso() { return engine.captureSettings.supportsManualIso(); }
    public boolean supportsManualExposure() { return engine.captureSettings.supportsManualExposure(); }
    public Range<Integer> isoRange() { return engine.captureSettings.isoRange(); }
    public Range<Long> exposureRange() { return engine.captureSettings.exposureRange(); }
    public int[] supportedAwbModes() { return engine.captureSettings.supportedAwbModes(); }
    public int[] supportedEffectModes() { return engine.captureSettings.supportedEffectModes(); }
    public boolean supportsManualFocus() { return engine.captureSettings.supportsManualFocus(); }
    public float minimumFocusDistance() { return engine.captureSettings.minimumFocusDistance(); }

    public void setManualFocus(boolean enabled, float distanceDiopters) {
        engine.captureSettings.setManualFocus(enabled, distanceDiopters);
        engine.requestController.applyCurrentRequest();
    }
    public void setColorEffectMode(int mode) {
        engine.captureSettings.setColorEffectMode(mode);
        engine.requestController.applyCurrentRequest();
    }
    public void setManualIso(boolean enabled, int value) {
        engine.captureSettings.setManualIso(enabled, value);
        engine.requestController.applyCurrentRequest();
    }
    public void setManualExposure(boolean enabled, long valueNs) {
        engine.captureSettings.setManualExposure(enabled, valueNs);
        engine.requestController.applyCurrentRequest();
    }
    public void setWhiteBalanceMode(int mode) {
        engine.captureSettings.setWhiteBalanceMode(mode);
        engine.requestController.applyCurrentRequest();
    }

    public Range<Integer> exposureCompensationRange() {
        return engine.captureSettings.exposureCompensationRange();
    }
    public float exposureCompensationStep() {
        return engine.captureSettings.exposureCompensationStep();
    }
    public boolean supportsExposureCompensation() {
        return engine.captureSettings.supportsExposureCompensation();
    }
    public boolean supportsAeLock() { return engine.captureSettings.supportsAeLock(); }
    public void setExposureCompensation(int steps) {
        engine.captureSettings.setExposureCompensation(steps);
        engine.requestController.applyCurrentRequest();
    }
    public void setAeLock(boolean locked) {
        engine.captureSettings.setAeLock(locked);
        engine.requestController.applyCurrentRequest();
    }

    public void onPreviewSurfaceChanged(int width, int height) {
        engine.onPreviewSurfaceChanged(width, height);
    }
    public void startPreview() { engine.startPreview(); }
    public boolean configurePreviewBufferSize(Size videoSize) {
        return engine.configurePreviewBufferSize(videoSize);
    }
    public void setFullSensorFramingEnabled(boolean enabled) {
        engine.setFullSensorFramingEnabled(enabled);
    }
    public boolean isFullSensorPreviewActive() {
        return engine.isFullSensorPreviewActive();
    }
    public double getPreviewAspectRatio() {
        return engine.getPreviewAspectRatio();
    }
    public String getFullSensorPreviewStatus() {
        return engine.getFullSensorPreviewStatus();
    }
    public void captureStill() { engine.captureStill(); }
    public void startRecording(boolean withAudio) { engine.startRecording(withAudio); }
    public void stopRecording() { engine.stopRecording(); }
    public void close() { engine.close(); }
}
