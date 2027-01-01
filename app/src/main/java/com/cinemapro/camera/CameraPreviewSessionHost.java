package com.cinemapro.camera;

import android.content.Context;
import android.hardware.camera2.CameraCaptureSession;
import android.hardware.camera2.CameraDevice;
import android.hardware.camera2.CaptureRequest;
import android.hardware.camera2.params.StreamConfigurationMap;
import android.view.Surface;
import android.view.SurfaceHolder;

/** Adapts preview surfaces and Camera2 session callbacks to the engine. */
final class CameraPreviewSessionHost implements CameraPreviewSessionController.Host {
    private final CameraControllerEngine engine;
    private final CameraEngineState state;

    CameraPreviewSessionHost(CameraControllerEngine engine) {
        this.engine = engine;
        this.state = engine.state;
    }

    @Override public Context previewContext() { return state.context; }
    @Override public SurfaceHolder previewHolder() { return state.previewHolder; }
    @Override public Surface previewSurface() { return state.previewSurface; }
    @Override public Surface stillCaptureSurface() { return engine.stillCapture.surface(); }
    @Override public StreamConfigurationMap previewStreamMap() { return state.streamMap; }
    @Override public boolean isFullSensorFramingEnabled() {
        return state.fullSensorFramingEnabled;
    }
    @Override public double previewSensorAspectRatio() {
        return engine.lensCatalog.getSensorAspectRatio(state.characteristics);
    }
    @Override public CameraDevice previewDevice() { return state.device; }
    @Override public CameraCaptureSession previewSession() { return state.session; }
    @Override public boolean isPreviewRecording() { return engine.recordingController.isRecording(); }
    @Override public boolean isPreviewClosing() { return state.closing; }
    @Override public void applyPreviewSettings(CaptureRequest.Builder builder) {
        engine.requestController.applySettings(builder);
    }
    @Override public boolean isCurrentPreviewDevice(CameraDevice expected) {
        return state.device == expected;
    }
    @Override public void onPreviewSessionConfigured(CameraDevice expected,
            CameraCaptureSession configured, CaptureRequest.Builder request) {
        engine.onPreviewSessionConfigured(expected, configured, request);
    }
    @Override public void onPreviewSessionConfigureFailed(CameraDevice expected) {
        engine.onPreviewSessionConfigureFailed(expected);
    }
    @Override public void onPreviewSessionStartFailed(CameraDevice expected, String message) {
        engine.onPreviewSessionStartFailed(expected, message);
    }
}
