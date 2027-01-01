package com.cinemapro.camera;

import android.app.Activity;
import android.view.View;
import android.widget.TextView;
import android.widget.Toast;

/** Workspace-facing host adapter for project, options, audio, and media UI. */
final class CameraWorkspaceHost implements WorkspacePanelController.Host, MediaWorkspaceController.Host {
    private final Activity activity;
    private final CameraSettingsStore settings;
    private CameraSessionHost cameraSessionHost;

    private VideoModeController videoModes;
    private ExposureControlController exposure;
    private RecordingUiController recordingUi;
    private PermissionFlowController permissions;
    private MediaWorkspaceController mediaWorkspace;
    private CameraControlsPanelController controlsPanel;
    private WorkspacePanelController workspacePanels;

    CameraWorkspaceHost(Activity activity, CameraSettingsStore settings) {
        this.activity = activity;
        this.settings = settings;
    }

    void attach(VideoModeController videoModes, ExposureControlController exposure,
            RecordingUiController recordingUi, PermissionFlowController permissions,
            MediaWorkspaceController mediaWorkspace, CameraControlsPanelController controlsPanel,
            WorkspacePanelController workspacePanels) {
        this.videoModes = videoModes;
        this.exposure = exposure;
        this.recordingUi = recordingUi;
        this.permissions = permissions;
        this.mediaWorkspace = mediaWorkspace;
        this.controlsPanel = controlsPanel;
        this.workspacePanels = workspacePanels;
        applyGridLinePreference();
    }

    void setCameraSessionHost(CameraSessionHost host) {
        cameraSessionHost = host;
    }

    void showMenu() {
        workspacePanels.showMenu();
    }

    boolean onBackPressed() {
        return workspacePanels.onBackPressed();
    }

    @Override public Activity activity() {
        return activity;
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
        setMenuToggleEnabled("grid_lines", !settings.menuToggleEnabled("grid_lines"));
    }

    @Override public String frameLineValue() {
        return videoModes.getAspectRatio();
    }

    @Override public boolean menuToggleEnabled(String key) {
        return settings.menuToggleEnabled(key);
    }

    @Override public void setMenuToggleEnabled(String key, boolean enabled) {
        settings.setMenuToggleEnabled(key, enabled);
        if ("grid_lines".equals(key)) {
            View lines = activity.findViewById(R.id.frame_lines);
            if (lines != null) lines.setVisibility(enabled ? View.VISIBLE : View.GONE);
        } else if ("full_sensor_framing".equals(key) && cameraSessionHost != null) {
            cameraSessionHost.setFullSensorFramingEnabled(enabled);
        }
    }

    @Override public void chooseFrameLines() {
        videoModes.chooseAspectRatio();
    }

    @Override public void calibrateLevel() {
        Toast.makeText(activity, "Level calibration is not available yet.",
                Toast.LENGTH_SHORT).show();
    }

    private void applyGridLinePreference() {
        View lines = activity.findViewById(R.id.frame_lines);
        if (lines != null) {
            lines.setVisibility(settings.menuToggleEnabled("grid_lines")
                    ? View.VISIBLE : View.GONE);
        }
    }

    @Override public boolean recording() {
        return recordingUi.isRecording();
    }

    @Override public void requestLegacyStoragePermission() {
        permissions.requestLegacyStoragePermission();
    }
}
