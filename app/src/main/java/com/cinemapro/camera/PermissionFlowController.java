package com.cinemapro.camera;

import android.Manifest;
import android.app.Activity;
import android.content.pm.PackageManager;
import android.os.Build;
import android.widget.Toast;

/** Owns runtime permission checks, request codes, requests, and result routing. */
final class PermissionFlowController {
    static final int REQUEST_CAMERA = 7;
    static final int REQUEST_AUDIO = 8;
    static final int REQUEST_STORAGE = 9;

    private final Activity activity;
    private final CameraSessionController cameraSession;
    private final MediaWorkspaceController mediaWorkspace;

    PermissionFlowController(Activity activity, CameraSessionController cameraSession,
            MediaWorkspaceController mediaWorkspace) {
        this.activity = activity;
        this.cameraSession = cameraSession;
        this.mediaWorkspace = mediaWorkspace;
    }

    boolean hasCameraPermission() {
        return activity.checkSelfPermission(Manifest.permission.CAMERA)
                == PackageManager.PERMISSION_GRANTED;
    }

    boolean hasAudioPermission() {
        return activity.checkSelfPermission(Manifest.permission.RECORD_AUDIO)
                == PackageManager.PERMISSION_GRANTED;
    }

    boolean hasLegacyStoragePermission() {
        return Build.VERSION.SDK_INT > 28
                || activity.checkSelfPermission(Manifest.permission.READ_EXTERNAL_STORAGE)
                == PackageManager.PERMISSION_GRANTED;
    }

    void requestCameraPermission() {
        activity.requestPermissions(new String[]{Manifest.permission.CAMERA}, REQUEST_CAMERA);
    }

    void requestAudioPermission() {
        activity.requestPermissions(new String[]{Manifest.permission.RECORD_AUDIO}, REQUEST_AUDIO);
    }

    void requestLegacyStoragePermission() {
        activity.requestPermissions(new String[]{Manifest.permission.READ_EXTERNAL_STORAGE}, REQUEST_STORAGE);
    }

    void onRequestPermissionsResult(int request, int[] results) {
        boolean granted = results != null && results.length > 0
                && results[0] == PackageManager.PERMISSION_GRANTED;
        if (request == REQUEST_CAMERA) {
            cameraSession.onCameraPermissionResult(granted);
        } else if (request == REQUEST_STORAGE) {
            if (!granted) {
                Toast.makeText(activity,
                        "Storage permission is needed to list saved files on Android 8–9.",
                        Toast.LENGTH_LONG).show();
            }
            mediaWorkspace.refreshClipSummary();
            cameraSession.openIfReady();
        } else if (request == REQUEST_AUDIO) {
            cameraSession.onAudioPermissionResult(granted);
        }
    }
}
