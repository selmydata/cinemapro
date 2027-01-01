package com.cinemapro.camera;

import android.app.Activity;
import android.os.Bundle;
import android.view.View;
import android.widget.TextView;

/** Android entry point; camera behavior is owned by focused controllers. */
public final class MainActivity extends Activity {
    private CameraActivityHost cameraHost;
    private CameraSessionController cameraSessionController;
    private CameraActivityLifecycleController lifecycleController;

    @Override protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        getWindow().setFlags(1024, 1024);
        getWindow().addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        setContentView(R.layout.activity_main);

        CameraSettingsStore settings = new CameraSettingsStore(this);
        cameraHost = new CameraActivityHost(this, settings);

        VideoModeController videoModes = new VideoModeController(settings.preferences(), cameraHost);
        ExposureControlController exposure = new ExposureControlController(cameraHost);
        MediaWorkspaceController mediaWorkspace = new MediaWorkspaceController(cameraHost);
        PreviewLayoutController previewLayout = new PreviewLayoutController(this);
        CameraReadoutController readouts = new CameraReadoutController(this, cameraHost);
        CameraControlsPanelController controlsPanel =
                new CameraControlsPanelController(this, videoModes, exposure);
        WorkspacePanelController workspacePanels = new WorkspacePanelController(cameraHost);

        cameraSessionController = new CameraSessionController(this, cameraHost);
        PermissionFlowController permissions =
                new PermissionFlowController(this, cameraSessionController, mediaWorkspace);
        RecordingUiController recordingUi =
                new RecordingUiController(this, readouts, mediaWorkspace, videoModes);
        CameraReadyCoordinator cameraReady =
                new CameraReadyCoordinator(videoModes, exposure, cameraSessionController, cameraHost);
        lifecycleController = new CameraActivityLifecycleController(this, permissions,
                cameraSessionController, recordingUi, mediaWorkspace);

        cameraHost.attach(videoModes, exposure, cameraSessionController, readouts,
                recordingUi, cameraReady, permissions, mediaWorkspace, controlsPanel,
                workspacePanels, previewLayout);

        controlsPanel.bind();
        controlsPanel.refresh();
        ((TextView) findViewById(R.id.project_title)).setText(settings.projectName());
        findViewById(R.id.viewfinder_container).addOnLayoutChangeListener(
                (view, left, top, right, bottom, oldLeft, oldTop, oldRight, oldBottom) ->
                        cameraHost.adjustPreviewBounds());

        findViewById(R.id.menu_button).setOnClickListener(view -> cameraHost.showMenu());
        findViewById(R.id.clips_button).setOnClickListener(view -> cameraHost.showClips());
        findViewById(R.id.record_button).setOnClickListener(
                view -> cameraSessionController.toggleRecording());
        findViewById(R.id.grab_button).setOnClickListener(
                view -> cameraSessionController.captureFrame());

        cameraSessionController.bindPreviewSurface();
        cameraSessionController.requestStartupPermissions();
        recordingUi.updateReadouts();
        mediaWorkspace.refreshClipSummary();
    }

    @Override public void onBackPressed() {
        if (cameraHost != null && cameraHost.onBackPressed()) return;
        super.onBackPressed();
    }

    @Override public void onRequestPermissionsResult(
            int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (cameraHost != null) cameraHost.onPermissionsResult(requestCode, grantResults);
    }

    @Override protected void onResume() {
        super.onResume();
        if (lifecycleController != null) lifecycleController.onResume();
    }

    @Override protected void onPause() {
        if (lifecycleController != null) lifecycleController.onPause();
        super.onPause();
    }

    @Override protected void onDestroy() {
        if (lifecycleController != null) lifecycleController.onDestroy();
        super.onDestroy();
    }
}
