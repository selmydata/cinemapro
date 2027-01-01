package com.cinemapro.camera;

import android.app.Activity;
import android.os.Bundle;
import android.widget.TextView;

/** Android entry point; camera behavior is owned by focused controllers. */
public final class MainActivity extends Activity {
    private CameraWorkspaceHost workspaceHost;
    private CameraSessionHost sessionHost;
    private CameraSessionController cameraSessionController;
    private CameraActivityLifecycleController lifecycleController;

    @Override protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        getWindow().setFlags(1024, 1024);
        getWindow().addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        setContentView(R.layout.activity_main);

        CameraSettingsStore settings = new CameraSettingsStore(this);
        workspaceHost = new CameraWorkspaceHost(this, settings);
        sessionHost = new CameraSessionHost(this, settings);
        workspaceHost.setCameraSessionHost(sessionHost);
        CameraOptionsHost optionsHost = new CameraOptionsHost(this, settings);

        VideoModeController videoModes = new VideoModeController(settings.preferences(), optionsHost);
        ExposureControlController exposure = new ExposureControlController(optionsHost);
        MediaWorkspaceController mediaWorkspace = new MediaWorkspaceController(workspaceHost);
        PreviewLayoutController previewLayout = new PreviewLayoutController(this);
        CameraReadoutController readouts = new CameraReadoutController(this, sessionHost);
        CameraControlsPanelController controlsPanel =
                new CameraControlsPanelController(this, videoModes, exposure);
        WorkspacePanelController workspacePanels = new WorkspacePanelController(workspaceHost);

        cameraSessionController = new CameraSessionController(this, sessionHost);
        PermissionFlowController permissions =
                new PermissionFlowController(this, cameraSessionController, mediaWorkspace);
        RecordingUiController recordingUi =
                new RecordingUiController(this, readouts, mediaWorkspace, videoModes);
        CameraReadyCoordinator cameraReady =
                new CameraReadyCoordinator(videoModes, exposure, cameraSessionController, sessionHost);
        lifecycleController = new CameraActivityLifecycleController(this, permissions,
                cameraSessionController, recordingUi, mediaWorkspace);

        workspaceHost.attach(videoModes, exposure, recordingUi, permissions,
                mediaWorkspace, controlsPanel, workspacePanels);
        sessionHost.attach(videoModes, previewLayout, permissions, recordingUi, cameraReady);
        optionsHost.attach(videoModes, exposure, sessionHost, recordingUi,
                controlsPanel, workspacePanels, previewLayout);

        controlsPanel.bind();
        controlsPanel.refresh();
        ((TextView) findViewById(R.id.project_title)).setText(settings.projectName());
        findViewById(R.id.viewfinder_container).addOnLayoutChangeListener(
                (view, left, top, right, bottom, oldLeft, oldTop, oldRight, oldBottom) ->
                        sessionHost.adjustPreviewBounds());

        findViewById(R.id.menu_button).setOnClickListener(view -> workspaceHost.showMenu());
        findViewById(R.id.clips_button).setOnClickListener(view -> workspaceHost.showClips());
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
        if (workspaceHost != null && workspaceHost.onBackPressed()) return;
        super.onBackPressed();
    }

    @Override public void onRequestPermissionsResult(
            int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (sessionHost != null) sessionHost.onPermissionsResult(requestCode, grantResults);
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
