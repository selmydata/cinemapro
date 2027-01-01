package com.cinemapro.camera;

import android.app.Activity;

/** Coordinates camera, recording, and media controller behavior across Activity lifecycle events. */
final class CameraActivityLifecycleController {
    private final Activity activity;
    private final PermissionFlowController permissions;
    private final CameraSessionController cameraSession;
    private final RecordingUiController recordingUi;
    private final MediaWorkspaceController mediaWorkspace;

    CameraActivityLifecycleController(Activity activity, PermissionFlowController permissions,
            CameraSessionController cameraSession, RecordingUiController recordingUi,
            MediaWorkspaceController mediaWorkspace) {
        this.activity = activity;
        this.permissions = permissions;
        this.cameraSession = cameraSession;
        this.recordingUi = recordingUi;
        this.mediaWorkspace = mediaWorkspace;
    }

    void onResume() {
        if (permissions.hasCameraPermission()) {
            cameraSession.openIfReady();
        }
        recordingUi.updateReadouts();
        mediaWorkspace.refreshClipSummary();
    }

    void onPause() {
        recordingUi.onPause();
        cameraSession.close();
    }

    void onDestroy() {
        recordingUi.onDestroy();
        activity.getWindow().clearFlags(
                android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
    }
}
