package com.cinemapro.camera;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.content.pm.PackageManager;
import android.os.Bundle;
import android.os.SystemClock;
import android.os.Build;
import android.view.SurfaceView;
import android.view.View;
import android.widget.HorizontalScrollView;
import android.widget.ScrollView;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import java.util.Collections;
import java.util.List;
import java.util.Locale;

/** Cinema Pro style camera UI backed by Camera2 and MediaRecorder. */
public final class MainActivity extends Activity implements OptionPanelController.Host, ProjectSettingsPanel.Host, ClipGalleryController.Host, ClipReelController.Host, CameraSessionController.Host, CameraReadoutController.Host, VideoModeController.Host, ExposureControlController.Host {
    private static final int REQUEST_CAMERA_PERMISSION = 7;
    private static final int REQUEST_AUDIO_PERMISSION = 8;
    private static final int REQUEST_STORAGE_PERMISSION = 9;
    private static final String PREFS = "cinema_camera_settings";
    private static final String PREF_PROJECT_NAME = "project_name";
    private static final String PREF_AUDIO_ENABLED = "audio_enabled";

    private CameraController camera;
    private CameraSessionController cameraSessionController;
    private CinemaMediaRepository mediaRepository;
    private ControlTileController controls;
    private OptionPanelController optionPanelController;
    private ProjectSettingsPanel projectSettingsPanel;
    private ClipGalleryController clipGalleryController;
    private PreviewLayoutController previewLayoutController;
    private ClipReelController clipReelController;
    private CameraReadoutController cameraReadoutController;
    private VideoModeController videoModeController;
    private ExposureControlController exposureControlController;
    private SurfaceView preview;
    private TextView status;
    private SharedPreferences preferences;

    private boolean previewSurfaceReady;
    private boolean recording;
    private boolean audioEnabled = true;
    private long recordingStartedAtMs;
    @Override public void onCreate(Bundle saved) {
        super.onCreate(saved);
        getWindow().setFlags(1024, 1024);
        getWindow().addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        setContentView(R.layout.activity_main);
        controls = new ControlTileController(this);
        mediaRepository = new CinemaMediaRepository(this);
        optionPanelController = new OptionPanelController(this, this);
        projectSettingsPanel = new ProjectSettingsPanel(this, optionPanelController, this);
        clipGalleryController = new ClipGalleryController(this, this);
        previewLayoutController = new PreviewLayoutController(this);
        clipReelController = new ClipReelController(this);
        cameraReadoutController = new CameraReadoutController(this, this);

        preferences = getSharedPreferences(PREFS, MODE_PRIVATE);
        videoModeController = new VideoModeController(preferences, this);
        exposureControlController = new ExposureControlController(this);
        preview = findViewById(R.id.camera_preview);
        cameraSessionController = new CameraSessionController(this, this);
        status = findViewById(R.id.status_text);
        ((TextView) findViewById(R.id.project_title)).setText(
                preferences.getString(PREF_PROJECT_NAME, "PROJECT 01"));
        findViewById(R.id.viewfinder_container).addOnLayoutChangeListener(
                (v, left, top, right, bottom, oldLeft, oldTop, oldRight, oldBottom) ->
                        adjustPreviewBounds());

        controls.bind(R.id.resolution_control, "RESOLUTION", videoModeController.getResolution(), videoModeController::chooseResolution);
        controls.bind(R.id.fps_control, "FPS", videoModeController.getFrameRateLabel(), videoModeController::chooseFrameRate);
        controls.bind(R.id.look_control, "LOOK", videoModeController.getLook(), videoModeController::chooseLook);
        controls.bind(R.id.aspect_control, "ASPECT", videoModeController.getAspectRatio(), videoModeController::chooseAspectRatio);
        controls.bind(R.id.lens_control, "LENS", videoModeController.getLens(), videoModeController::chooseLens);
        controls.bind(R.id.iso_control, "ISO", exposureControlController.iso(), exposureControlController::chooseIso);
        controls.bind(R.id.wb_control, "WB", exposureControlController.whiteBalance(), exposureControlController::chooseWhiteBalance);
        controls.bind(R.id.shutter_control, "SHUTTER", exposureControlController.shutter(), exposureControlController::chooseShutter);
        controls.bind(R.id.focus_control, "FOCUS", exposureControlController.focus(), exposureControlController::chooseFocus);
        controls.bind(R.id.ev_control, "EV", exposureControlController.exposureCompensationLabel(), exposureControlController::chooseExposureCompensation);
        controls.bind(R.id.ae_lock_control, "AE LOCK", exposureControlController.aeLockLabel(), exposureControlController::chooseAeLock);

        findViewById(R.id.menu_button).setOnClickListener(v -> showMenu());
        findViewById(R.id.clips_button).setOnClickListener(v -> showClips());
        findViewById(R.id.record_button).setOnClickListener(v -> cameraSessionController.toggleRecording());
        findViewById(R.id.grab_button).setOnClickListener(v -> cameraSessionController.captureFrame());

        cameraSessionController.bindPreviewSurface();

        audioEnabled = preferences.getBoolean(PREF_AUDIO_ENABLED, true);
        cameraSessionController.requestStartupPermissions();
        refresh();
        updateReadouts();
        refreshClipSummary();
    }

    @Override public void refresh() {
        controls.setValue(R.id.resolution_control, videoModeController.getResolution());
        controls.setValue(R.id.fps_control, videoModeController.getFrameRateLabel());
        controls.setValue(R.id.look_control, videoModeController.getLook());
        controls.setValue(R.id.aspect_control, videoModeController.getAspectRatio());
        controls.setValue(R.id.lens_control, videoModeController.getLens());
        controls.setValue(R.id.iso_control, exposureControlController.iso());
        controls.setValue(R.id.wb_control, exposureControlController.whiteBalance());
        controls.setValue(R.id.shutter_control, exposureControlController.shutter());
        controls.setValue(R.id.focus_control, exposureControlController.focus());
        controls.setValue(R.id.ev_control, exposureControlController.exposureCompensationLabel());
        controls.setValue(R.id.ae_lock_control, exposureControlController.aeLockLabel());
    }

    @Override public void onReadoutTick() {
        updateReadouts();
    }

    @Override public boolean isRecordingForReadout() {
        return recording;
    }

    private void updateReadouts() {
        String clipNumberText = null;
        TextView clipNumber = findViewById(R.id.clip_number);
        if (clipNumber != null && mediaRepository.canRead() && !recording) {
            int videos = 0;
            for (CinemaMediaItem item : mediaRepository.query()) if (item.video) videos++;
            clipNumberText = String.format(Locale.US, "%03d", videos + 1);
        }
        cameraReadoutController.render(recording, recordingStartedAtMs, videoModeController.parseFrameRate(),
                clipNumberText);
    }

    @Override public void onCameraSessionReady() {
        if (videoModeController.restoreDeferredLensIfNeeded()) return;
        status.setText("CAMERA READY");
        videoModeController.configureInitialVideoModeIfNeeded();
        videoModeController.syncFromCamera();
        adjustPreviewBounds();
        exposureControlController.applyExposureControls();
        exposureControlController.applyWhiteBalance();
        videoModeController.applyLook();
        exposureControlController.applyFocusControl();
        exposureControlController.applyExposureCompensation();
        exposureControlController.applyAeLock();
        updateReadouts();
        cameraSessionController.startPendingRecordingIfReady();
    }

    @Override public void onCameraSessionError(String message) {
        recording = false;
        updateRecordButton();
        videoModeController.syncCurrentLens();
        status.setText("CAMERA ERROR");
        cameraReadoutController.stopTicker();
        Toast.makeText(this, message, Toast.LENGTH_LONG).show();
    }

    @Override public void onRecordingStarted() {
        recording = true;
        recordingStartedAtMs = SystemClock.elapsedRealtime();
        status.setText("RECORDING");
        ((TextView) findViewById(R.id.codec_readout)).setText("H.264");
        updateRecordButton();
        cameraReadoutController.startTicker();
    }

    @Override public void onRecordingStopped(String savedLocation) {
        recording = false;
        status.setText("CAMERA READY");
        updateRecordButton();
        cameraReadoutController.stopTicker();
        updateReadouts();
        if (savedLocation != null) {
            String destination = savedLocation.startsWith("content://")
                    ? "Movies/CinemaPro" : "app-specific Movies/CinemaPro storage";
            Toast.makeText(this, "Video saved to " + destination + ".", Toast.LENGTH_LONG).show();
        } else {
            Toast.makeText(this, "Recording was not saved.", Toast.LENGTH_LONG).show();
        }
        refreshClipSummary();
    }

    @Override public void onImageCaptured(String savedLocation) {
        status.setText(recording ? "RECORDING" : "CAMERA READY");
        refreshClipSummary();
        String destination = savedLocation.startsWith("content://")
                ? "Pictures/CinemaPro" : "app-specific Pictures/CinemaPro storage";
        Toast.makeText(this, "Frame saved to " + destination + ".", Toast.LENGTH_LONG).show();
    }

    @Override public void onImageCaptureError(String message) {
        status.setText(recording ? "RECORDING" : "CAMERA READY");
        Toast.makeText(this, message, Toast.LENGTH_LONG).show();
    }

    private void adjustPreviewBounds() {
        previewLayoutController.adjustPreviewBounds(videoModeController.getSelectedSize(),
                preview, videoModeController.getSelectedAspectRatio());
    }

    @Override public void showNotSupported(String control) {
        new AlertDialog.Builder(this)
                .setMessage(getString(R.string.control_not_supported, control))
                .setPositiveButton(android.R.string.ok, null)
                .show();
    }

    @Override public boolean cameraReady() {
        if (camera == null || videoModeController.getSelectedSize() == null) {
            Toast.makeText(this, "Camera is still initializing.", Toast.LENGTH_SHORT).show();
            return false;
        }
        return true;
    }

    private void updateRecordButton() {
        cameraReadoutController.updateRecordButton(recording);
    }

    private LinearLayout activeOptionPanel;
    private String activePanelOriginal;
    private String activePanelSelected;
    private String activePanelIso;
    private String activePanelShutter;
    private boolean restoringOptionPanel;
    private java.util.function.Consumer<String> activePanelResult;

    private void pick(String title, String[] choices, java.util.function.Consumer<String> result) {
        showOptionPanel(title, choices, currentControlValue(title), result);
    }

    private String currentControlValue(String title) {
        int id;
        switch (title.toUpperCase(Locale.US)) {
            case "ASPECT RATIO": id = R.id.aspect_control; break;
            case "ISO": id = R.id.iso_control; break;
            case "RESOLUTION": id = R.id.resolution_control; break;
            case "FRAME RATE": id = R.id.fps_control; break;
            case "LENS DISCOVERY": id = R.id.lens_control; break;
            case "SHUTTER SPEED": id = R.id.shutter_control; break;
            case "LOOK": id = R.id.look_control; break;
            case "FOCUS": id = R.id.focus_control; break;
            case "WHITE BALANCE": id = R.id.wb_control; break;
            case "EXPOSURE": id = R.id.ev_control; break;
            case "AE LOCK": id = R.id.ae_lock_control; break;
            default: return "";
        }
        return ((TextView) ((LinearLayout) findViewById(id)).findViewById(R.id.control_value)).getText().toString();
    }

    private void showOptionPanel(String title, String[] choices, String original,
            java.util.function.Consumer<String> result) {
        showOptionPanel(title, choices, null, original, result);
    }

    private void showOptionPanel(String title, String[] choices, String[] details,
            String original, java.util.function.Consumer<String> result) {
        LinearLayout workspace = findViewById(R.id.right_workspace);
        ScrollView settings = findViewById(R.id.settings_panel);
        LinearLayout actions = findViewById(R.id.capture_actions);
        if (activeOptionPanel != null) workspace.removeView(activeOptionPanel);
        activePanelOriginal = original;
        activePanelSelected = original;
        activePanelIso = exposureControlController.iso();
        activePanelShutter = exposureControlController.shutter();
        activePanelResult = result;
        settings.setVisibility(View.GONE);
        activeOptionPanel = optionPanelController.create(title, choices, details, original, result);
        workspace.addView(activeOptionPanel, workspace.indexOfChild(actions),
                new LinearLayout.LayoutParams(-1, 0, 3.15f));
    }

    @Override public String currentPanelChoice(String title, String[] choices, String fallback) {
        if ("RESOLUTION".equals(title) || "FRAME RATE".equals(title)
                || "LENS DISCOVERY".equals(title)) {
            return videoModeController.currentPanelChoice(title, choices, fallback);
        }
        String current = "AUDIO RECORDING".equals(title)
                ? (audioEnabled ? "MICROPHONE ON" : "MICROPHONE OFF")
                : currentControlValue(title);
        for (String choice : choices) if (choice.equals(current)) return current;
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

    @Override public void cancelOptionPanel() {
        restoringOptionPanel = true;
        if (activePanelResult != null && activePanelOriginal != null && !activePanelOriginal.isEmpty()) {
            if (!activePanelOriginal.equals(activePanelSelected)) activePanelResult.accept(activePanelOriginal);
            if (!exposureControlController.iso().equals(activePanelIso)
                    || !exposureControlController.shutter().equals(activePanelShutter)) {
                exposureControlController.restoreExposureSelection(activePanelIso, activePanelShutter);
            }
        }
        restoringOptionPanel = false;
        closeOptionPanel();
    }

    @Override public boolean hasActiveOptionPanel() {
        return activeOptionPanel != null;
    }

    @Override public void setActivePanelSelected(String value) {
        activePanelSelected = value;
    }

    @Override public void closeOptionPanel() {
        LinearLayout workspace = findViewById(R.id.right_workspace);
        ScrollView settings = findViewById(R.id.settings_panel);
        if (activeOptionPanel != null) workspace.removeView(activeOptionPanel);
        activeOptionPanel = null;
        activePanelResult = null;
        activePanelOriginal = null;
        activePanelSelected = null;
        settings.setVisibility(View.VISIBLE);
        refresh();
    }

    @Override public void onBackPressed() {
        if (activeOptionPanel != null) cancelOptionPanel();
        else super.onBackPressed();
    }

    @Override public void unsupported(String feature) {
        status.setText("UNSUPPORTED");
        Toast.makeText(this, feature + " is not supported by this camera.",
                Toast.LENGTH_LONG).show();
    }

    private void showMenu() {
        String[] choices = new String[]{
                "PROJECT SETTINGS", "CINEMA LIBRARY", "FRAME LINES", "AUDIO RECORDING"
        };
        String[] details = new String[]{
                "Rename the active recording project",
                "Browse captured video clips and frame grabs",
                "Show or hide the viewfinder composition guides",
                audioEnabled ? "Microphone input is enabled" : "Microphone input is disabled"
        };
        showOptionPanel("PROJECT MENU", choices, details, "", value -> {
            closeOptionPanel();
            if ("PROJECT SETTINGS".equals(value)) showProject();
            else if ("CINEMA LIBRARY".equals(value)) showClips();
            else if ("FRAME LINES".equals(value)) {
                View lines = findViewById(R.id.frame_lines);
                lines.setVisibility(lines.getVisibility() == View.VISIBLE ? View.GONE : View.VISIBLE);
            } else if ("AUDIO RECORDING".equals(value)) {
                showAudioSettings();
            }
        });
    }

    private void showAudioSettings() {
        String[] choices = new String[]{"MICROPHONE ON", "MICROPHONE OFF"};
        String[] details = new String[]{
                "Include microphone audio in new video clips",
                "Record video without audio input"
        };
        String original = audioEnabled ? choices[0] : choices[1];
        showOptionPanel("AUDIO RECORDING", choices, details, original, value -> {
            audioEnabled = choices[0].equals(value);
            preferences.edit().putBoolean(PREF_AUDIO_ENABLED, audioEnabled).apply();
            Toast.makeText(this, audioEnabled ? "Audio recording enabled."
                    : "Videos will be recorded without audio.", Toast.LENGTH_SHORT).show();
        });
    }

    private void showProject() {
        if (activeOptionPanel != null) closeOptionPanel();
        LinearLayout workspace = findViewById(R.id.right_workspace);
        ScrollView settings = findViewById(R.id.settings_panel);
        LinearLayout actions = findViewById(R.id.capture_actions);
        settings.setVisibility(View.GONE);

        activeOptionPanel = projectSettingsPanel.create();
        workspace.addView(activeOptionPanel, workspace.indexOfChild(actions),
                new LinearLayout.LayoutParams(-1, 0, 3.15f));
    }

    @Override public String currentProjectName() {
        return preferences.getString(PREF_PROJECT_NAME, "PROJECT 01");
    }

    @Override public void saveProjectName(String value) {
        preferences.edit().putString(PREF_PROJECT_NAME, value).apply();
        ((TextView) findViewById(R.id.project_title)).setText(value);
        closeOptionPanel();
    }

    private void showClips() {
        if (!mediaRepository.canRead()) {
            requestPermissions(new String[]{Manifest.permission.READ_EXTERNAL_STORAGE},
                    REQUEST_STORAGE_PERMISSION);
            return;
        }

        List<CinemaMediaItem> items = mediaRepository.query();
        clipGalleryController.show(items, currentProjectName());
    }

    @Override public void openMediaItem(CinemaMediaItem item) {
        mediaRepository.open(item);
    }

    private void refreshClipSummary() {
        LinearLayout reel = findViewById(R.id.clip_reel);
        HorizontalScrollView reelScroll = findViewById(R.id.clip_reel_scroll);
        if (reel == null || reelScroll == null) return;
        if (!mediaRepository.canRead()) {
            clipReelController.render(reel, reelScroll, Collections.emptyList(),
                    "STORAGE PERMISSION REQUIRED");
            return;
        }
        List<CinemaMediaItem> items = mediaRepository.query();
        clipReelController.render(reel, reelScroll, items,
                items.isEmpty() ? "NO CLIPS RECORDED" : null);
    }

    @Override public Bitmap loadMediaThumbnail(CinemaMediaItem item) {
        return mediaRepository.loadThumbnail(item, dp(104), dp(62));
    }

    @Override public int dp(float value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }

    @Override public void onRequestPermissionsResult(int request, String[] permissions, int[] results) {
        super.onRequestPermissionsResult(request, permissions, results);
        boolean granted = results.length > 0 && results[0] == PackageManager.PERMISSION_GRANTED;
        if (request == REQUEST_CAMERA_PERMISSION) {
            cameraSessionController.onCameraPermissionResult(granted);
        } else if (request == REQUEST_STORAGE_PERMISSION) {
            if (!granted) {
                Toast.makeText(this, "Storage permission is needed to list saved files on Android 8–9.",
                        Toast.LENGTH_LONG).show();
            }
            refreshClipSummary();
            cameraSessionController.openIfReady();
        } else if (request == REQUEST_AUDIO_PERMISSION) {
            cameraSessionController.onAudioPermissionResult(granted);
        }
    }

    @Override public Activity activity() { return this; }

    @Override public SharedPreferences preferences() { return preferences; }

    @Override public boolean recording() { return recording; }

    @Override public int frameRate() { return videoModeController.parseFrameRate(); }

    @Override public void showExposureOptions(String title, String[] choices, String[] details,
            String original, java.util.function.Consumer<String> result) {
        showOptionPanel(title, choices, details, original, result);
    }

    @Override public void setExposureStatus(String value) {
        if (status != null) status.setText(value);
    }

    @Override public void showVideoOptionPanel(String title, String[] choices, String[] details,
            String original, java.util.function.Consumer<String> result) {
        showOptionPanel(title, choices, details, original, result);
    }

    @Override public void adjustVideoPreviewBounds() {
        adjustPreviewBounds();
    }

    @Override public void onVideoFrameRateChanged() {
        exposureControlController.adaptManualShutterForFrameRate();
    }

    @Override public void setVideoModeStatus(String message) {
        if (status != null) status.setText(message);
    }

    @Override public void showVideoModeToast(String message, int duration) {
        Toast.makeText(this, message, duration).show();
    }

    @Override public void showVideoModeUnsupported(String feature) {
        unsupported(feature);
    }

    @Override public boolean isRestoringOptionPanel() {
        return restoringOptionPanel;
    }

    @Override public SurfaceView previewView() { return preview; }

    @Override public boolean isPreviewSurfaceReady() { return previewSurfaceReady; }

    @Override public void setPreviewSurfaceReady(boolean ready) { previewSurfaceReady = ready; }

    @Override public boolean hasCameraPermission() {
        return checkSelfPermission(Manifest.permission.CAMERA)
                == PackageManager.PERMISSION_GRANTED;
    }

    @Override public boolean hasLegacyStoragePermission() {
        return Build.VERSION.SDK_INT > 28
                || checkSelfPermission(Manifest.permission.READ_EXTERNAL_STORAGE)
                == PackageManager.PERMISSION_GRANTED;
    }

    @Override public void requestCameraPermission() {
        requestPermissions(new String[]{Manifest.permission.CAMERA}, REQUEST_CAMERA_PERMISSION);
    }

    @Override public void requestLegacyStoragePermission() {
        requestPermissions(new String[]{Manifest.permission.READ_EXTERNAL_STORAGE},
                REQUEST_STORAGE_PERMISSION);
    }

    @Override public String preferredCameraId() {
        return videoModeController.getPreferredCameraId();
    }

    @Override public CameraController camera() { return camera; }

    @Override public void setCamera(CameraController value) {
        camera = value;
        videoModeController.setCamera(value);
    }

    @Override public boolean isCameraReady() {
        return camera != null && videoModeController.getSelectedSize() != null;
    }

    @Override public boolean isAudioEnabled() { return audioEnabled; }

    @Override public boolean hasAudioPermission() {
        return checkSelfPermission(Manifest.permission.RECORD_AUDIO)
                == PackageManager.PERMISSION_GRANTED;
    }

    @Override public void requestAudioPermission() {
        requestPermissions(new String[]{Manifest.permission.RECORD_AUDIO}, REQUEST_AUDIO_PERMISSION);
    }

    @Override public void setStatusText(String text) {
        status.setText(text);
    }

    @Override public void onCameraPermissionDenied() {
        status.setText("CAMERA PERMISSION REQUIRED");
        Toast.makeText(this, "Camera permission is required to use Cinema Pro.",
                Toast.LENGTH_LONG).show();
    }

    @Override public void onCameraInitializing() {
        Toast.makeText(this, "Camera is still initializing.", Toast.LENGTH_SHORT).show();
    }

    @Override public void onPreviewSurfaceDestroyed() {
        recording = false;
        updateRecordButton();
    }

    @Override protected void onResume() {
        super.onResume();
        if (checkSelfPermission(Manifest.permission.CAMERA)
                == PackageManager.PERMISSION_GRANTED) {
            cameraSessionController.openIfReady();
        }
        updateReadouts();
        refreshClipSummary();
    }

    @Override protected void onPause() {
        cameraReadoutController.stopTicker();
        cameraSessionController.close();
        recording = false;
        updateRecordButton();
        super.onPause();
    }

    @Override protected void onDestroy() {
        cameraReadoutController.stopTicker();
        getWindow().clearFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        super.onDestroy();
    }
}
