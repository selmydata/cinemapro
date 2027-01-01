package com.cinemapro.camera;

import android.app.Activity;
import android.view.SurfaceHolder;
import android.view.SurfaceView;

/** Owns CameraController creation, preview-surface binding and session teardown. */
final class CameraSessionController {
    interface Host {
        SurfaceView previewView();
        boolean isPreviewSurfaceReady();
        void setPreviewSurfaceReady(boolean ready);
        boolean hasCameraPermission();
        boolean hasLegacyStoragePermission();
        void requestCameraPermission();
        void requestLegacyStoragePermission();
        String preferredCameraId();
        CameraController camera();
        void setCamera(CameraController camera);
        void onCameraSessionReady();
        void onCameraSessionError(String message);
        void onRecordingStarted();
        void onRecordingStopped(String savedLocation);
        void onImageCaptured(String savedLocation);
        void onImageCaptureError(String message);
        void onPreviewSurfaceDestroyed();
        boolean isCameraReady();
        boolean isAudioEnabled();
        boolean hasAudioPermission();
        void requestAudioPermission();
        void setStatusText(String text);
        void onCameraInitializing();
        void onCameraPermissionDenied();
    }

    private boolean pendingRecordingStart;
    private boolean pendingRecordingWithAudio;

    private final Activity activity;
    private final Host host;

    CameraSessionController(Activity activity, Host host) {
        this.activity = activity;
        this.host = host;
    }

    void bindPreviewSurface() {
        SurfaceView preview = host.previewView();
        if (preview == null) return;
        preview.getHolder().addCallback(new SurfaceHolder.Callback() {
            @Override public void surfaceCreated(SurfaceHolder holder) {
                host.setPreviewSurfaceReady(true);
                openIfReady();
            }

            @Override public void surfaceChanged(
                    SurfaceHolder holder, int format, int width, int height) {
                CameraController camera = host.camera();
                if (camera != null) camera.onPreviewSurfaceChanged(width, height);
            }

            @Override public void surfaceDestroyed(SurfaceHolder holder) {
                host.setPreviewSurfaceReady(false);
                close();
                host.onPreviewSurfaceDestroyed();
            }
        });
    }

    void requestStartupPermissions() {
        if (!host.hasCameraPermission()) {
            host.requestCameraPermission();
            return;
        }
        if (!host.hasLegacyStoragePermission()) {
            host.requestLegacyStoragePermission();
        }
        openIfReady();
    }

    void onCameraPermissionResult(boolean granted) {
        if (granted) {
            requestStartupPermissions();
        } else {
            cancelPendingRecording();
            host.onCameraPermissionDenied();
        }
    }

    void onAudioPermissionResult(boolean granted) {
        if (granted) {
            startRecording(true);
        } else {
            promptSilentRecording();
        }
    }

    void openIfReady() {
        if (!host.isPreviewSurfaceReady() || host.camera() != null
                || !host.hasCameraPermission()) return;

        CameraController camera = new CameraController(activity);
        host.setCamera(camera);
        SurfaceView preview = host.previewView();
        camera.open(preview.getHolder(), host.preferredCameraId(),
                new CameraController.Listener() {
            @Override public void onReady() {
                activity.runOnUiThread(host::onCameraSessionReady);
            }

            @Override public void onError(String message) {
                activity.runOnUiThread(() -> host.onCameraSessionError(message));
            }

            @Override public void onRecordingStarted() {
                activity.runOnUiThread(host::onRecordingStarted);
            }

            @Override public void onRecordingStopped(String savedLocation) {
                activity.runOnUiThread(() -> host.onRecordingStopped(savedLocation));
            }

            @Override public void onImageCaptured(String savedLocation) {
                activity.runOnUiThread(() -> host.onImageCaptured(savedLocation));
            }

            @Override public void onImageCaptureError(String message) {
                activity.runOnUiThread(() -> host.onImageCaptureError(message));
            }
        });
    }

    void beginRecording() {
        if (!host.isAudioEnabled()) {
            startRecording(false);
        } else if (host.hasAudioPermission()) {
            startRecording(true);
        } else {
            host.requestAudioPermission();
        }
    }

    void promptSilentRecording() {
        new android.app.AlertDialog.Builder(activity)
                .setTitle("Microphone permission denied")
                .setMessage("This video will not contain audio. Record video without audio?")
                .setPositiveButton("Record without audio", (dialog, which) -> startRecording(false))
                .setNegativeButton("Cancel", null)
                .show();
    }

    void captureFrame() {
        if (!host.isCameraReady()) {
            host.onCameraInitializing();
            return;
        }
        host.setStatusText("GRABBING FRAME");
        captureStill();
    }

    void toggleRecording() {
        if (!host.isCameraReady()) {
            host.onCameraInitializing();
            return;
        }
        CameraController camera = host.camera();
        if (camera.isRecording()) {
            host.setStatusText("SAVING VIDEO");
            stopRecording();
        } else {
            host.setStatusText(host.isAudioEnabled()
                    ? "CHECKING MICROPHONE" : "PREPARING RECORDING");
            beginRecording();
        }
    }

    void startRecording(boolean withAudio) {
        CameraController camera = host.camera();
        if (camera == null || !camera.isCaptureSessionReady()) {
            pendingRecordingStart = true;
            pendingRecordingWithAudio = withAudio;
            openIfReady();
            return;
        }
        pendingRecordingStart = false;
        camera.startRecording(withAudio);
    }

    void cancelPendingRecording() {
        pendingRecordingStart = false;
    }

    void startPendingRecordingIfReady() {
        CameraController camera = host.camera();
        if (pendingRecordingStart && camera != null && camera.isCaptureSessionReady()) {
            boolean withAudio = pendingRecordingWithAudio;
            pendingRecordingStart = false;
            camera.startRecording(withAudio);
        }
    }

    void captureStill() {
        CameraController camera = host.camera();
        if (camera != null) camera.captureStill();
    }

    void stopRecording() {
        CameraController camera = host.camera();
        if (camera != null) camera.stopRecording();
    }

    void close() {
        CameraController camera = host.camera();
        if (camera != null) {
            camera.close();
            host.setCamera(null);
        }
    }
}
