package com.cinemapro.camera;

import android.content.Context;
import android.hardware.camera2.CameraCaptureSession;
import android.hardware.camera2.CameraCharacteristics;
import android.hardware.camera2.CameraDevice;
import android.hardware.camera2.CameraManager;
import android.hardware.camera2.params.StreamConfigurationMap;
import android.util.Range;
import android.util.Size;

/** Adapts camera engine state and feature services to device open/switch lifecycle. */
final class CameraDeviceLifecycleHost implements CameraDeviceLifecycleController.Host {
    private final CameraControllerEngine engine;
    private final CameraEngineState state;

    CameraDeviceLifecycleHost(CameraControllerEngine engine) {
        this.engine = engine;
        this.state = engine.state;
    }

    @Override public Context deviceContext() { return state.context; }
    @Override public CameraManager deviceManager() { return state.manager; }
    @Override public CameraLensCatalog lensCatalog() { return engine.lensCatalog; }
    @Override public CameraVideoCapabilities videoCapabilityProvider() { return engine.videoCapabilities; }
    @Override public String cameraId() { return state.cameraId; }
    @Override public void setCameraId(String id) { state.cameraId = id; }
    @Override public CameraCharacteristics characteristics() { return state.characteristics; }
    @Override public void setCharacteristics(CameraCharacteristics value) { state.characteristics = value; }
    @Override public StreamConfigurationMap streamMap() { return state.streamMap; }
    @Override public void setStreamMap(StreamConfigurationMap value) { state.streamMap = value; }
    @Override public Size selectedSize() { return state.selectedSize; }
    @Override public void setSelectedSize(Size value) { state.selectedSize = value; }
    @Override public int selectedFrameRate() { return state.selectedFps; }
    @Override public void setSelectedFrameRate(int value) { state.selectedFps = value; }
    @Override public Range<Integer> selectedFrameRateRange() { return state.selectedFpsRange; }
    @Override public void setSelectedFrameRateRange(Range<Integer> value) { state.selectedFpsRange = value; }
    @Override public long maximumFrameDurationNs() { return state.maxFrameDurationNs; }
    @Override public void setMaximumFrameDurationNs(long value) { state.maxFrameDurationNs = value; }
    @Override public CameraDevice device() { return state.device; }
    @Override public void setDevice(CameraDevice value) { state.device = value; }
    @Override public CameraCaptureSession session() { return state.session; }
    @Override public void setSession(CameraCaptureSession value) { state.session = value; }
    @Override public void clearCaptureRequest() { state.request = null; }
    @Override public boolean isClosing() { return state.closing; }
    @Override public boolean isRecording() { return engine.isRecording(); }
    @Override public boolean configurePreviewBufferSize(Size videoSize) {
        return engine.configurePreviewBufferSize(videoSize);
    }
    @Override public void startPreview() { engine.startPreview(); }
    @Override public void startStillCaptureWorker() { engine.stillCapture.start(); }
    @Override public void createStillImageReader(Size size) { engine.stillCapture.createImageReader(size); }
    @Override public void recreateStillImageReader(Size size) { engine.stillCapture.recreateImageReader(size); }
    @Override public void notifyDeviceError(String message) { engine.notifyError(message); }
}
