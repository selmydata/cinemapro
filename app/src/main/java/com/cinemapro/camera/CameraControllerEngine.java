package com.cinemapro.camera;

import android.Manifest;
import android.content.pm.PackageManager;
import android.hardware.camera2.CameraCaptureSession;
import android.hardware.camera2.CameraDevice;
import android.util.Size;
import android.view.SurfaceHolder;

/** Composition root and lifecycle coordinator for the independent camera features. */
final class CameraControllerEngine {
    final CameraEngineState state;
    final CameraLensCatalog lensCatalog;
    final CameraVideoCapabilities videoCapabilities;
    final CameraStillCaptureController stillCapture;
    final CameraRecordingController recordingController;
    final CameraCaptureSettings captureSettings;
    final CameraPreviewSessionController previewController;
    final CameraDeviceLifecycleController deviceLifecycle;
    final CameraCaptureRequestController requestController;
    final CameraVideoModeController videoModeController;

    CameraControllerEngine(android.content.Context context) {
        state = new CameraEngineState(context);
        lensCatalog = new CameraLensCatalog(state.context, state.manager);
        videoCapabilities = new CameraVideoCapabilities();
        captureSettings = new CameraCaptureSettings(new CameraCaptureSettingsHost(state));
        stillCapture = new CameraStillCaptureController(new CameraStillCaptureHost(this));
        recordingController = new CameraRecordingController(new CameraRecordingHost(this));
        previewController = new CameraPreviewSessionController(new CameraPreviewSessionHost(this));
        deviceLifecycle = new CameraDeviceLifecycleController(new CameraDeviceLifecycleHost(this));
        requestController = new CameraCaptureRequestController(this);
        videoModeController = new CameraVideoModeController(state, videoCapabilities,
                previewController, stillCapture, recordingController, requestController);
    }

    void open(SurfaceHolder holder, String preferredCameraId, CameraController.Listener callback) {
        state.previewHolder = holder;
        state.previewSurface = holder == null ? null : holder.getSurface();
        state.listener = callback;
        state.closing = false;
        if (state.context.checkSelfPermission(Manifest.permission.CAMERA)
                != PackageManager.PERMISSION_GRANTED) {
            callback.onError(state.context.getString(R.string.camera_permission_missing));
            return;
        }
        deviceLifecycle.open(preferredCameraId);
    }

    void onPreviewSurfaceChanged(int width, int height) {
        previewController.onPreviewSurfaceChanged(width, height);
    }

    void startPreview() {
        previewController.startPreview();
    }

    boolean configurePreviewBufferSize(Size size) {
        return previewController.configurePreviewBufferSize(size);
    }

    void setFullSensorFramingEnabled(boolean enabled) {
        if (state.fullSensorFramingEnabled == enabled) return;
        state.fullSensorFramingEnabled = enabled;
        if (state.device == null || state.session == null || state.selectedSize == null
                || recordingController.isRecording() || recordingController.isStarting()) return;
        CameraCaptureSession previous = state.session;
        try { previous.stopRepeating(); } catch (Exception ignored) { }
        previous.close();
        state.session = null;
        state.request = null;
        if (!previewController.configurePreviewBufferSize(state.selectedSize)) {
            notifyError(state.context.getString(R.string.camera_preview_1080p_unavailable));
            return;
        }
        if (previewController.isBufferReady()) previewController.startPreview();
    }

    void onRecordingSessionConfigureFailed() {
        if (state.selectedSize == null || !previewController.isFullSensorPreviewActive()) return;
        previewController.setFullSensorFallbackReason(
                "Camera2 could not combine the wider preview with the recorder output.");
        previewController.configurePreviewBufferSize(state.selectedSize, false);
    }

    boolean isFullSensorPreviewActive() {
        return previewController.isFullSensorPreviewActive();
    }

    String getFullSensorPreviewStatus() {
        return previewController.getFullSensorPreviewStatus();
    }

    double getPreviewAspectRatio() {
        return previewController.getPreviewAspectRatio();
    }

    void captureStill() {
        stillCapture.captureStill();
    }

    void startRecording(boolean withAudio) {
        recordingController.startRecording(withAudio);
    }

    void stopRecording() {
        recordingController.stopRecording();
    }

    boolean isRecording() {
        return recordingController.isRecording();
    }

    boolean isCaptureSessionReady() {
        return state.device != null && state.session != null;
    }

    int outputOrientation() {
        return CameraOutputOrientation.calculate(state.context, state.characteristics);
    }

    void close() {
        state.closing = true;
        recordingController.close();
        if (state.session != null) {
            state.session.close();
            state.session = null;
        }
        if (state.device != null) {
            state.device.close();
            state.device = null;
        }
        state.request = null;
        stillCapture.close(state.context.getString(R.string.frame_grab_cancelled));
        previewController.reset();
        deviceLifecycle.cancel();
    }

    void onPreviewSessionConfigured(CameraDevice expected, CameraCaptureSession configured,
            android.hardware.camera2.CaptureRequest.Builder previewRequest) {
        if (state.device != expected || state.closing) {
            configured.close();
            return;
        }
        if (!previewController.isConfiguredForRequestedMode()) {
            configured.close();
            state.session = null;
            state.request = null;
            if (state.selectedSize == null
                    || !previewController.configurePreviewBufferSize(state.selectedSize)) {
                notifyError(state.context.getString(R.string.camera_preview_1080p_unavailable));
                return;
            }
            if (previewController.isBufferReady()) previewController.startPreview();
            return;
        }
        state.session = configured;
        state.request = previewRequest;
        requestController.applyCurrentRequest();
        if (deviceLifecycle.isSwitchingCamera()) deviceLifecycle.onSwitchReady();
        if (state.listener != null) state.listener.onReady();
    }

    void onPreviewSessionConfigureFailed(CameraDevice expected) {
        if (state.device != expected || state.closing) return;
        state.session = null;
        if (retryStandardPreviewAfterFullSensorFailure()) return;
        if (deviceLifecycle.isSwitchingCamera()) {
            state.device.close();
            state.device = null;
            deviceLifecycle.handleCameraOpenFailure(
                    state.context.getString(R.string.camera_preview_config_failed));
        } else {
            notifyError(state.context.getString(R.string.camera_preview_config_failed));
        }
    }

    void onPreviewSessionStartFailed(CameraDevice expected, String message) {
        if (retryStandardPreviewAfterFullSensorFailure()) return;
        if (deviceLifecycle.isSwitchingCamera()) {
            if (state.device != null) {
                state.device.close();
                state.device = null;
            }
            deviceLifecycle.handleCameraOpenFailure(message);
        } else {
            notifyError(message);
        }
    }

    private boolean retryStandardPreviewAfterFullSensorFailure() {
        if (!previewController.isFullSensorPreviewActive() || state.selectedSize == null
                || state.device == null || state.closing) return false;
        if (!previewController.configurePreviewBufferSize(state.selectedSize, false)) return false;
        previewController.setFullSensorFallbackReason(
                "Camera2 rejected the wider preview stream combination.");
        if (previewController.isBufferReady()) previewController.startPreview();
        return true;
    }

    void notifyError(String message) {
        if (state.listener != null) state.listener.onError(message);
    }
}
