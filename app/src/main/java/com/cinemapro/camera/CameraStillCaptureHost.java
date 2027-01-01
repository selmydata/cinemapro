package com.cinemapro.camera;

import android.content.Context;
import android.hardware.camera2.CameraCaptureSession;
import android.hardware.camera2.CameraCharacteristics;
import android.hardware.camera2.CameraDevice;
import android.hardware.camera2.CaptureRequest;
import android.hardware.camera2.params.StreamConfigurationMap;

/** Adapts active engine state and callbacks to still-image capture. */
final class CameraStillCaptureHost implements CameraStillCaptureController.Host {
    private final CameraControllerEngine engine;
    private final CameraEngineState state;

    CameraStillCaptureHost(CameraControllerEngine engine) {
        this.engine = engine;
        this.state = engine.state;
    }

    @Override public Context captureContext() { return state.context; }
    @Override public StreamConfigurationMap captureStreamMap() { return state.streamMap; }
    @Override public CameraDevice captureDevice() { return state.device; }
    @Override public CameraCharacteristics captureCharacteristics() { return state.characteristics; }
    @Override public CameraCaptureSession captureSession() { return state.session; }
    @Override public CaptureRequest.Builder captureRequest() { return state.request; }
    @Override public boolean captureIsRecording() { return engine.recordingController.isRecordingActive(); }
    @Override public boolean captureIsRecordingStarting() { return engine.recordingController.isStarting(); }
    @Override public boolean captureIsManualFocus() { return engine.captureSettings.isManualFocus(); }
    @Override public void applyCaptureSettings(CaptureRequest.Builder builder) {
        engine.requestController.applySettings(builder);
    }
    @Override public int captureOutputOrientation() { return engine.outputOrientation(); }
    @Override public void notifyCaptureCameraError(String message) { engine.notifyError(message); }
    @Override public void onCapturedImage(String location) {
        if (state.listener != null) state.listener.onImageCaptured(location);
    }
    @Override public void onCaptureImageError(String message) {
        if (state.listener != null) state.listener.onImageCaptureError(message);
    }
}
