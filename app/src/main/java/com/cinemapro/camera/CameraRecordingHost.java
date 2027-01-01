package com.cinemapro.camera;

import android.content.Context;
import android.hardware.camera2.CameraCaptureSession;
import android.hardware.camera2.CameraDevice;
import android.hardware.camera2.CaptureRequest;
import android.util.Range;
import android.util.Size;
import android.view.Surface;

/** Adapts camera engine services and lifecycle callbacks to MediaRecorder. */
final class CameraRecordingHost implements CameraRecordingController.Host {
    private final CameraControllerEngine engine;
    private final CameraEngineState state;

    CameraRecordingHost(CameraControllerEngine engine) {
        this.engine = engine;
        this.state = engine.state;
    }

    @Override public Context recordingContext() { return state.context; }
    @Override public CameraDevice recordingDevice() { return state.device; }
    @Override public CameraCaptureSession recordingSession() { return state.session; }
    @Override public void setRecordingSession(CameraCaptureSession value) { state.session = value; }
    @Override public void setRecordingRequest(CaptureRequest.Builder value) { state.request = value; }
    @Override public void onRecordingSessionConfigureFailed() {
        engine.onRecordingSessionConfigureFailed();
    }
    @Override public Surface recordingPreviewSurface() { return state.previewSurface; }
    @Override public Surface recordingImageSurface() { return engine.stillCapture.surface(); }
    @Override public Size recordingSelectedSize() { return state.selectedSize; }
    @Override public int recordingFrameRate() { return state.selectedFps; }
    @Override public Range<Integer> recordingFrameRateRange() { return state.selectedFpsRange; }
    @Override public boolean isRecordingPreviewBufferReady() { return engine.previewController.isBufferReady(); }
    @Override public boolean isVideoModeStillSupported(Size size, int fps) {
        return engine.videoModeController.isModeSupported(size, fps);
    }
    @Override public boolean isCameraClosing() { return state.closing; }
    @Override public void applyRecordingSettings(CaptureRequest.Builder builder) {
        engine.requestController.applySettings(builder);
    }
    @Override public int recordingOutputOrientation() { return engine.outputOrientation(); }
    @Override public int recommendedRecordingBitRate(Size size, int fps) {
        return engine.videoModeController.recommendedVideoBitRate(size, fps);
    }
    @Override public void restartCameraPreview() { engine.startPreview(); }
    @Override public void notifyRecordingCameraError(String message) { engine.notifyError(message); }
    @Override public void onVideoRecordingStarted() {
        if (state.listener != null) state.listener.onRecordingStarted();
    }
    @Override public void onVideoRecordingStopped(String location) {
        if (state.listener != null) state.listener.onRecordingStopped(location);
    }
}
