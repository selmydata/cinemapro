package com.cinemapro.camera;

import android.app.Activity;
import android.os.SystemClock;
import android.widget.TextView;
import android.widget.Toast;

/** Owns recording presentation state, elapsed-time readouts, and capture result messaging. */
final class RecordingUiController {
    private final Activity activity;
    private final CameraReadoutController readouts;
    private final MediaWorkspaceController mediaWorkspace;
    private final VideoModeController videoModes;

    private boolean recording;
    private long recordingStartedAtMs;

    RecordingUiController(Activity activity, CameraReadoutController readouts,
            MediaWorkspaceController mediaWorkspace, VideoModeController videoModes) {
        this.activity = activity;
        this.readouts = readouts;
        this.mediaWorkspace = mediaWorkspace;
        this.videoModes = videoModes;
    }

    boolean isRecording() {
        return recording;
    }

    void updateReadouts() {
        String clipNumber = mediaWorkspace.nextVideoClipNumber();
        readouts.render(recording, recordingStartedAtMs, videoModes.parseFrameRate(), clipNumber);
    }

    void onCameraSessionError(String message) {
        recording = false;
        updateRecordButton();
        videoModes.syncCurrentLens();
        status().setText("CAMERA ERROR");
        readouts.stopTicker();
        Toast.makeText(activity, message, Toast.LENGTH_LONG).show();
    }

    void onRecordingStarted() {
        recording = true;
        recordingStartedAtMs = SystemClock.elapsedRealtime();
        status().setText("RECORDING");
        ((TextView) activity.findViewById(R.id.codec_readout)).setText("H.264");
        updateRecordButton();
        readouts.startTicker();
    }

    void onRecordingStopped(String savedLocation) {
        recording = false;
        status().setText("CAMERA READY");
        updateRecordButton();
        readouts.stopTicker();
        updateReadouts();
        if (savedLocation != null) {
            String destination = savedLocation.startsWith("content://")
                    ? "Movies/CinemaPro" : "app-specific Movies/CinemaPro storage";
            Toast.makeText(activity, "Video saved to " + destination + ".",
                    Toast.LENGTH_LONG).show();
        } else {
            Toast.makeText(activity, "Recording was not saved.", Toast.LENGTH_LONG).show();
        }
        mediaWorkspace.refreshClipSummary();
    }

    void onImageCaptured(String savedLocation) {
        status().setText(recording ? "RECORDING" : "CAMERA READY");
        mediaWorkspace.refreshClipSummary();
        String destination = savedLocation.startsWith("content://")
                ? "Pictures/CinemaPro" : "app-specific Pictures/CinemaPro storage";
        Toast.makeText(activity, "Frame saved to " + destination + ".",
                Toast.LENGTH_LONG).show();
    }

    void onImageCaptureError(String message) {
        status().setText(recording ? "RECORDING" : "CAMERA READY");
        Toast.makeText(activity, message, Toast.LENGTH_LONG).show();
    }

    void onPreviewSurfaceDestroyed() {
        recording = false;
        updateRecordButton();
    }

    void onPause() {
        readouts.stopTicker();
        recording = false;
        updateRecordButton();
    }

    void onDestroy() {
        readouts.stopTicker();
    }

    private void updateRecordButton() {
        readouts.updateRecordButton(recording);
    }

    private TextView status() {
        return activity.findViewById(R.id.status_text);
    }
}
