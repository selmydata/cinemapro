package com.cinemapro.camera;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.SharedPreferences;
import android.view.SurfaceView;
import android.view.View;
import android.widget.TextView;
import android.widget.Toast;

/** Adapter between Android Activity resources and the focused camera controllers. */
final class CameraActivityHost implements WorkspacePanelController.Host,
        MediaWorkspaceController.Host, CameraReadyCoordinator.Host,
        CameraSessionController.Host, CameraReadoutController.Host,
        VideoModeController.Host, ExposureControlController.Host {

    private final Activity activity;
    private final CameraSettingsStore settings;

    private VideoModeController videoModes;
    private ExposureControlController exposure;
    private CameraSessionController cameraSession;
    private CameraReadoutController readouts;
    private RecordingUiController recordingUi;
    private CameraReadyCoordinator cameraReady;
    private PermissionFlowController permissions;
    private MediaWorkspaceController mediaWorkspace;
    private CameraControlsPanelController controlsPanel;
    private WorkspacePanelController workspacePanels;
    private PreviewLayoutController previewLayout;

    private CameraController camera;
    private boolean previewSurfaceReady;

    CameraActivityHost(Activity activity, CameraSettingsStore settings) {
        this.activity = activity;
        this.settings = settings;
    }

    void attach(VideoModeController videoModes, ExposureControlController exposure,
            CameraSessionController cameraSession, CameraReadoutController readouts,
            RecordingUiController recordingUi, CameraReadyCoordinator cameraReady,
            PermissionFlowController permissions, MediaWorkspaceController mediaWorkspace,
            CameraControlsPanelController controlsPanel, WorkspacePanelController workspacePanels,
            PreviewLayoutController previewLayout) {
        this.videoModes = videoModes;
        this.exposure = exposure;
        this.cameraSession = cameraSession;
        this.readouts = readouts;
        this.recordingUi = recordingUi;
        this.cameraReady = cameraReady;
        this.permissions = permissions;
        this.mediaWorkspace = mediaWorkspace;
        this.controlsPanel = controlsPanel;
        this.workspacePanels = workspacePanels;
        this.previewLayout = previewLayout;
    }

    @Override public Activity activity() {
        return activity;
    }

    void showMenu() {
        workspacePanels.showMenu();
    }

    boolean onBackPressed() {
        return workspacePanels.onBackPressed();
    }

    void onPermissionsResult(int request, int[] results) {
        permissions.onRequestPermissionsResult(request, results);
    }

    @Override public int dp(float value) {
        return Math.round(value * activity.getResources().getDisplayMetrics().density);
    }

    @Override public String currentControlValue(String title) {
        return controlsPanel.valueForTitle(title);
    }

    @Override public String currentPanelChoice(String title, String[] choices, String fallback) {
        if ("RESOLUTION".equals(title) || "FRAME RATE".equals(title)
                || "LENS DISCOVERY".equals(title)) {
            return videoModes.currentPanelChoice(title, choices, fallback);
        }
        String current = "AUDIO RECORDING".equals(title)
                ? (settings.audioRecordingEnabled() ? "MICROPHONE ON" : "MICROPHONE OFF")
                : currentControlValue(title);
        for (String choice : choices) {
            if (choice.equals(current)) return current;
        }
        return fallback;
    }

    @Override public String panelChoiceDescription(String title, String choice) {
        if ("Camera look".equals(title)) return "Camera2 color effect · " + choice;
        if ("Aspect ratio".equals(title)) return "Preview framing guide · " + choice;
        if ("ISO".equals(title)) return "AUTO or sensor sensitivity in ISO";
        if ("Shutter speed".equals(title)) return "Sensor exposure duration";
        if ("White balance".equals(title)) return "Camera2 automatic white-balance preset";
        if ("Focus distance".equals(title)) return "Autofocus or manual lens position";
        return "Available camera setting";
    }

    @Override public void refresh() {
        controlsPanel.refresh();
    }

    @Override public String isoSelection() {
        return exposure.iso();
    }

    @Override public String shutterSelection() {
        return exposure.shutter();
    }

    @Override public void restoreExposureSelection(String iso, String shutter) {
        exposure.restoreExposureSelection(iso, shutter);
    }

    @Override public String projectName() {
        return settings.projectName();
    }

    @Override public void persistProjectName(String value) {
        settings.setProjectName(value);
        TextView title = activity.findViewById(R.id.project_title);
        if (title != null) title.setText(settings.projectName());
    }

    @Override public boolean isAudioRecordingEnabled() {
        return settings.audioRecordingEnabled();
    }

    @Override public void setAudioRecordingEnabled(boolean enabled) {
        settings.setAudioRecordingEnabled(enabled);
        Toast.makeText(activity, enabled ? "Audio recording enabled."
                : "Videos will be recorded without audio.", Toast.LENGTH_SHORT).show();
    }

    @Override public void showClips() {
        mediaWorkspace.showClips();
    }

    @Override public void toggleFrameLines() {
        View lines = activity.findViewById(R.id.frame_lines);
        if (lines != null) {
            lines.setVisibility(lines.getVisibility() == View.VISIBLE ? View.GONE : View.VISIBLE);
        }
    }

    @Override public boolean recording() {
        return recordingUi.isRecording();
    }

    @Override public void requestLegacyStoragePermission() {
        permissions.requestLegacyStoragePermission();
    }

    @Override public void setCameraReadyStatus() {
        status().setText("CAMERA READY");
    }

    @Override public void adjustPreviewBounds() {
        previewLayout.adjustPreviewBounds(videoModes.getSelectedSize(),
                activity.findViewById(R.id.camera_preview), videoModes.getSelectedAspectRatio());
    }

    @Override public void updateCameraReadouts() {
        recordingUi.updateReadouts();
    }

    @Override public SurfaceView previewView() {
        return activity.findViewById(R.id.camera_preview);
    }

    @Override public boolean isPreviewSurfaceReady() {
        return previewSurfaceReady;
    }

    @Override public void setPreviewSurfaceReady(boolean ready) {
        previewSurfaceReady = ready;
    }

    @Override public boolean hasCameraPermission() {
        return permissions.hasCameraPermission();
    }

    @Override public boolean hasLegacyStoragePermission() {
        return permissions.hasLegacyStoragePermission();
    }

    @Override public void requestCameraPermission() {
        permissions.requestCameraPermission();
    }

    @Override public void requestLegacyStoragePermission() {
        permissions.requestLegacyStoragePermission();
    }

    @Override public String preferredCameraId() {
        return videoModes.getPreferredCameraId();
    }

    @Override public CameraController camera() {
        return camera;
    }

    @Override public void setCamera(CameraController camera) {
        this.camera = camera;
        videoModes.setCamera(camera);
    }

    @Override public void onCameraSessionReady() {
        cameraReady.onCameraSessionReady();
    }

    @Override public void onCameraSessionError(String message) {
        recordingUi.onCameraSessionError(message);
    }

    @Override public void onRecordingStarted() {
        recordingUi.onRecordingStarted();
    }

    @Override public void onRecordingStopped(String savedLocation) {
        recordingUi.onRecordingStopped(savedLocation);
    }

    @Override public void onImageCaptured(String savedLocation) {
        recordingUi.onImageCaptured(savedLocation);
    }

    @Override public void onImageCaptureError(String message) {
        recordingUi.onImageCaptureError(message);
    }

    @Override public void onPreviewSurfaceDestroyed() {
        recordingUi.onPreviewSurfaceDestroyed();
    }

    @Override public boolean isCameraReady() {
        return camera != null && videoModes.getSelectedSize() != null;
    }

    @Override public boolean isAudioEnabled() {
        return settings.audioRecordingEnabled();
    }

    @Override public boolean hasAudioPermission() {
        return permissions.hasAudioPermission();
    }

    @Override public void requestAudioPermission() {
        permissions.requestAudioPermission();
    }

    @Override public void setStatusText(String text) {
        status().setText(text);
    }

    @Override public void onCameraInitializing() {
        Toast.makeText(activity, "Camera is still initializing.", Toast.LENGTH_SHORT).show();
    }

    @Override public void onCameraPermissionDenied() {
        status().setText("CAMERA PERMISSION REQUIRED");
        Toast.makeText(activity, "Camera permission is required to use Cinema Pro.",
                Toast.LENGTH_LONG).show();
    }

    @Override public void onReadoutTick() {
        recordingUi.updateReadouts();
    }

    @Override public boolean isRecordingForReadout() {
        return recordingUi.isRecording();
    }

    @Override public void showVideoOptionPanel(String title, String[] choices, String[] details,
            String original, java.util.function.Consumer<String> result) {
        workspacePanels.showOptionPanel(title, choices, details, original, result);
    }

    @Override public void adjustVideoPreviewBounds() {
        adjustPreviewBounds();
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

    @Override public SharedPreferences preferences() {
        return settings.preferences();
    }

    @Override public boolean cameraReady() {
        if (camera == null || videoModes.getSelectedSize() == null) {
            Toast.makeText(activity, "Camera is still initializing.", Toast.LENGTH_SHORT).show();
            return false;
        }
        return true;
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

    private TextView status() {
        return activity.findViewById(R.id.status_text);
    }
}
