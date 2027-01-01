package com.cinemapro.camera;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.SharedPreferences;
import android.widget.Toast;

/** Video-mode and exposure-controller host adapter. */
final class CameraOptionsHost implements VideoModeController.Host, ExposureControlController.Host {
    private final Activity activity;
    private final CameraSettingsStore settings;

    private VideoModeController videoModes;
    private ExposureControlController exposure;
    private CameraSessionHost cameraSession;
    private RecordingUiController recordingUi;
    private CameraControlsPanelController controlsPanel;
    private WorkspacePanelController workspacePanels;
    private PreviewLayoutController previewLayout;

    CameraOptionsHost(Activity activity, CameraSettingsStore settings) {
        this.activity = activity;
        this.settings = settings;
    }

    void attach(VideoModeController videoModes, ExposureControlController exposure,
            CameraSessionHost cameraSession, RecordingUiController recordingUi,
            CameraControlsPanelController controlsPanel, WorkspacePanelController workspacePanels,
            PreviewLayoutController previewLayout) {
        this.videoModes = videoModes;
        this.exposure = exposure;
        this.cameraSession = cameraSession;
        this.recordingUi = recordingUi;
        this.controlsPanel = controlsPanel;
        this.workspacePanels = workspacePanels;
        this.previewLayout = previewLayout;
    }

    @Override public void showVideoOptionPanel(String title, String[] choices, String[] details,
            String original, java.util.function.Consumer<String> result) {
        workspacePanels.showOptionPanel(title, choices, details, original, result);
    }

    @Override public void refresh() {
        controlsPanel.refresh();
    }

    @Override public void adjustVideoPreviewBounds() {
        previewLayout.adjustPreviewBounds(videoModes.getSelectedSize(),
                activity.findViewById(R.id.camera_preview), videoModes.getSelectedAspectRatio());
    }

    @Override public void onVideoFrameRateChanged() {
        exposure.adaptManualShutterForFrameRate();
    }

    @Override public void setVideoModeStatus(String message) {
        status().setText(message);
    }

    @Override public void showVideoModeToast(String message, int duration) {
        Toast.makeText(activity, message, duration).show();
    }

    @Override public void showVideoModeUnsupported(String feature) {
        unsupported(feature);
    }

    @Override public boolean isRestoringOptionPanel() {
        return workspacePanels.isRestoringOptionPanel();
    }

    @Override public Activity activity() {
        return activity;
    }

    @Override public CameraController camera() {
        return cameraSession.camera();
    }

    @Override public SharedPreferences preferences() {
        return settings.preferences();
    }

    @Override public boolean cameraReady() {
        if (!cameraSession.isCameraReady()) {
            Toast.makeText(activity, "Camera is still initializing.", Toast.LENGTH_SHORT).show();
            return false;
        }
        return true;
    }

    @Override public boolean recording() {
        return recordingUi.isRecording();
    }

    @Override public int frameRate() {
        return videoModes.parseFrameRate();
    }

    @Override public void showExposureOptions(String title, String[] choices, String[] details,
            String original, java.util.function.Consumer<String> result) {
        workspacePanels.showOptionPanel(title, choices, details, original, result);
    }

    @Override public void setExposureStatus(String value) {
        status().setText(value);
    }

    @Override public void showNotSupported(String control) {
        new AlertDialog.Builder(activity)
                .setMessage(activity.getString(R.string.control_not_supported, control))
                .setPositiveButton(android.R.string.ok, null)
                .show();
    }

    @Override public void unsupported(String feature) {
        status().setText("UNSUPPORTED");
        Toast.makeText(activity, feature + " is not supported by this camera.",
                Toast.LENGTH_LONG).show();
    }

    private android.widget.TextView status() {
        return activity.findViewById(R.id.status_text);
    }
}
