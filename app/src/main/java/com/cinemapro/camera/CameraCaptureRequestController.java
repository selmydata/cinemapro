package com.cinemapro.camera;

import android.hardware.camera2.CaptureRequest;

/** Applies exposure settings and refreshes the active repeating preview request. */
final class CameraCaptureRequestController {
    private final CameraEngineState state;
    private final CameraCaptureSettings settings;
    private final CameraRecordingController recording;
    private final CameraControllerEngine engine;

    CameraCaptureRequestController(CameraControllerEngine engine) {
        this.engine = engine;
        this.state = engine.state;
        this.settings = engine.captureSettings;
        this.recording = engine.recordingController;
    }

    void applySettings(CaptureRequest.Builder builder) {
        settings.applyTo(builder);
    }

    void applyCurrentRequest() {
        if (recording.isRecordingActive() || state.session == null || state.request == null) return;
        try {
            applySettings(state.request);
            state.session.setRepeatingRequest(state.request.build(), null, null);
        } catch (Exception e) {
            engine.notifyError(state.context.getString(
                    R.string.camera_settings_rejected_format, e.getMessage()));
        }
    }
}
