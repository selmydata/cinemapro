package com.cinemapro.camera;

import android.app.Activity;
import android.view.SurfaceView;
import android.widget.TextView;
import android.widget.Toast;

/** Camera-session and readout host adapter. */
final class CameraSessionHost implements CameraSessionController.Host,
        CameraReadoutController.Host, CameraReadyCoordinator.Host {

    private final Activity activity;
    private final CameraSettingsStore settings;

    private VideoModeController videoModes;
    private PreviewLayoutController previewLayout;
    private PermissionFlowController permissions;
    private RecordingUiController recordingUi;
    private CameraReadyCoordinator cameraReady;

    private CameraController camera;
    private boolean previewSurfaceReady;
    private boolean reportFullSensorStatusWhenReady;

    CameraSessionHost(Activity activity, CameraSettingsStore settings) {
        this.activity = activity;
        this.settings = settings;
    }

    void attach(VideoModeController videoModes, PreviewLayoutController previewLayout,
            PermissionFlowController permissions, RecordingUiController recordingUi,
            CameraReadyCoordinator cameraReady) {
        this.videoModes = videoModes;
        this.previewLayout = previewLayout;
        this.permissions = permissions;
        this.recordingUi = recordingUi;
        this.cameraReady = cameraReady;
    }

    void onPermissionsResult(int request, int[] results) {
        permissions.onRequestPermissionsResult(request, results);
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
        if (camera != null) {
            boolean enabled = settings.menuToggleEnabled("full_sensor_framing");
            camera.setFullSensorFramingEnabled(enabled);
            reportFullSensorStatusWhenReady = enabled;
        }
    }

    void setFullSensorFramingEnabled(boolean enabled) {
        reportFullSensorStatusWhenReady = enabled;
        if (camera != null) camera.setFullSensorFramingEnabled(enabled);
        adjustPreviewBounds();
    }

    @Override public void onCameraSessionReady() {
        cameraReady.onCameraSessionReady();
        if (reportFullSensorStatusWhenReady && camera != null) {
            reportFullSensorStatusWhenReady = false;
            Toast.makeText(activity, camera.getFullSensorPreviewStatus(), Toast.LENGTH_LONG).show();
        }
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

    @Override public void setCameraReadyStatus() {
        status().setText("CAMERA READY");
    }

    @Override public void adjustPreviewBounds() {
        boolean fullSensorActive = camera != null && camera.isFullSensorPreviewActive();
        double fullSensorAspect = fullSensorActive ? camera.getPreviewAspectRatio() : 0d;
        previewLayout.adjustPreviewBounds(videoModes.getSelectedSize(),
                activity.findViewById(R.id.camera_preview), videoModes.getSelectedAspectRatio(),
                fullSensorActive, fullSensorAspect);
    }

    @Override public void updateCameraReadouts() {
        recordingUi.updateReadouts();
    }

    private TextView status() {
        return activity.findViewById(R.id.status_text);
    }
}
