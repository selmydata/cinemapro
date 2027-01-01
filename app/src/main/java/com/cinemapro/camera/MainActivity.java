package com.cinemapro.camera;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.app.Dialog;
import android.content.SharedPreferences;
import android.content.Intent;
import android.content.ContentUris;
import android.content.IntentFilter;
import android.database.Cursor;
import android.graphics.Bitmap;
import android.graphics.drawable.ColorDrawable;
import android.content.pm.PackageManager;
import android.hardware.camera2.CaptureRequest;
import android.os.Bundle;
import android.os.Handler;
import android.os.SystemClock;
import android.os.Build;
import android.util.Size;
import android.net.Uri;
import android.provider.MediaStore;
import android.view.Gravity;
import android.text.InputType;
import android.view.SurfaceHolder;
import android.view.SurfaceView;
import android.view.View;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.ScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.text.SimpleDateFormat;

/** Cinema Pro style camera UI backed by Camera2 and MediaRecorder. */
public final class MainActivity extends Activity implements ExposureControlController.Host, OptionPanelController.Host, ProjectSettingsPanel.Host, ClipGalleryController.Host, ClipReelController.Host {
    private static final int REQUEST_CAMERA_PERMISSION = 7;
    private static final int REQUEST_AUDIO_PERMISSION = 8;
    private static final int REQUEST_STORAGE_PERMISSION = 9;
    private static final String PREFS = "cinema_camera_settings";
    private static final String PREF_VIDEO_SIZE = "video_size";
    private static final String PREF_FPS = "video_fps";
    private static final String PREF_PROJECT_NAME = "project_name";
    private static final String PREF_AUDIO_ENABLED = "audio_enabled";
    private static final String PREF_CAMERA_ID = "camera_id";
    private static final String PREF_ASPECT_RATIO = "aspect_ratio";

    private CameraController camera;
    private ControlTileController controls;
    private OptionPanelController optionPanelController;
    private ProjectSettingsPanel projectSettingsPanel;
    private ClipGalleryController clipGalleryController;
    private PreviewLayoutController previewLayoutController;
    private ClipReelController clipReelController;
    private CameraReadoutController cameraReadoutController;
    private ExposureControlController exposureControlController;
    private SurfaceView preview;
    private TextView status;
    private SharedPreferences preferences;
    private Size selectedSize;

    private String resolution = "AUTO";
    private String fps = "AUTO";
    private String lens = "1×";
    private String look = "STANDARD";
    private String aspectRatio = "16:9";
    private boolean previewSurfaceReady;
    private boolean initializedCameraMode;
    private boolean recording;
    private boolean audioEnabled = true;
    private boolean pendingRecordingStart;
    private boolean pendingRecordingWithAudio;
    private long recordingStartedAtMs;
    private final Handler uiHandler = new Handler();
    private final Runnable timecodeTicker = new Runnable() {
        @Override public void run() {
            updateReadouts();
            if (recording) uiHandler.postDelayed(this, 200L);
        }
    };


    @Override public void onCreate(Bundle saved) {
        super.onCreate(saved);
        getWindow().setFlags(1024, 1024);
        getWindow().addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        setContentView(R.layout.activity_main);
        controls = new ControlTileController(this);
        optionPanelController = new OptionPanelController(this, this);
        projectSettingsPanel = new ProjectSettingsPanel(this, optionPanelController, this);
        clipGalleryController = new ClipGalleryController(this, this);
        previewLayoutController = new PreviewLayoutController(this);
        clipReelController = new ClipReelController(this);
        cameraReadoutController = new CameraReadoutController(this);

        preferences = getSharedPreferences(PREFS, MODE_PRIVATE);
        exposureControlController = new ExposureControlController(this);
        aspectRatio = preferences.getString(PREF_ASPECT_RATIO, "16:9");
        preview = findViewById(R.id.camera_preview);
        status = findViewById(R.id.status_text);
        ((TextView) findViewById(R.id.project_title)).setText(
                preferences.getString(PREF_PROJECT_NAME, "PROJECT 01"));
        findViewById(R.id.viewfinder_container).addOnLayoutChangeListener(
                (v, left, top, right, bottom, oldLeft, oldTop, oldRight, oldBottom) ->
                        adjustPreviewBounds());

        controls.bind(R.id.resolution_control, "RESOLUTION", resolution, this::chooseResolution);
        controls.bind(R.id.fps_control, "FPS", fps, this::chooseFrameRate);
        controls.bind(R.id.look_control, "LOOK", look, this::chooseLook);
        controls.bind(R.id.aspect_control, "ASPECT", aspectRatio, this::chooseAspectRatio);
        controls.bind(R.id.lens_control, "LENS", lens, this::chooseLens);
        controls.bind(R.id.iso_control, "ISO", exposureControlController.iso(), exposureControlController::chooseIso);
        controls.bind(R.id.wb_control, "WB", exposureControlController.whiteBalance(), exposureControlController::chooseWhiteBalance);
        controls.bind(R.id.shutter_control, "SHUTTER", exposureControlController.shutter(), exposureControlController::chooseShutter);
        controls.bind(R.id.focus_control, "FOCUS", exposureControlController.focus(), exposureControlController::chooseFocus);
        controls.bind(R.id.ev_control, "EV", exposureControlController.exposureCompensationLabel(), exposureControlController::chooseExposureCompensation);
        controls.bind(R.id.ae_lock_control, "AE LOCK", exposureControlController.aeLockLabel(), exposureControlController::chooseAeLock);

        findViewById(R.id.menu_button).setOnClickListener(v -> showMenu());
        findViewById(R.id.clips_button).setOnClickListener(v -> showClips());
        findViewById(R.id.record_button).setOnClickListener(v -> toggleRecording());
        findViewById(R.id.grab_button).setOnClickListener(v -> captureFrame());

        preview.getHolder().addCallback(new SurfaceHolder.Callback() {
            @Override public void surfaceCreated(SurfaceHolder holder) {
                previewSurfaceReady = true;
                openIfReady();
            }
            @Override public void surfaceChanged(SurfaceHolder holder, int format, int width, int height) {
                if (camera != null) {
                    camera.onPreviewSurfaceChanged(width, height);
                }
            }
            @Override public void surfaceDestroyed(SurfaceHolder holder) {
                previewSurfaceReady = false;
                if (camera != null) {
                    camera.close();
                    camera = null;
                }
                initializedCameraMode = false;
                recording = false;
                updateRecordButton();
            }
        });

        audioEnabled = preferences.getBoolean(PREF_AUDIO_ENABLED, true);
        requestStartupPermissions();
        refresh();
        updateReadouts();
        refreshClipSummary();
    }

    @Override public void refresh() {
        controls.setValue(R.id.resolution_control, resolution);
        controls.setValue(R.id.fps_control, fps);
        controls.setValue(R.id.look_control, look);
        controls.setValue(R.id.aspect_control, aspectRatio);
        controls.setValue(R.id.lens_control, lens);
        controls.setValue(R.id.iso_control, exposureControlController.iso());
        controls.setValue(R.id.wb_control, exposureControlController.whiteBalance());
        controls.setValue(R.id.shutter_control, exposureControlController.shutter());
        controls.setValue(R.id.focus_control, exposureControlController.focus());
        controls.setValue(R.id.ev_control, exposureControlController.exposureCompensationLabel());
        controls.setValue(R.id.ae_lock_control, exposureControlController.aeLockLabel());
    }

    private void requestStartupPermissions() {
        if (checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.CAMERA}, REQUEST_CAMERA_PERMISSION);
            return;
        }
        if (Build.VERSION.SDK_INT <= 28
                && checkSelfPermission(Manifest.permission.READ_EXTERNAL_STORAGE)
                != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.READ_EXTERNAL_STORAGE},
                    REQUEST_STORAGE_PERMISSION);
        }
        openIfReady();
    }

    private boolean canReadCinemaMedia() {
        return Build.VERSION.SDK_INT >= 29
                || checkSelfPermission(Manifest.permission.READ_EXTERNAL_STORAGE)
                == PackageManager.PERMISSION_GRANTED;
    }

    private void beginRecording() {
        if (!audioEnabled) {
            startRecordingWithMode(false);
        } else if (checkSelfPermission(Manifest.permission.RECORD_AUDIO)
                == PackageManager.PERMISSION_GRANTED) {
            startRecordingWithMode(true);
        } else {
            requestPermissions(new String[]{Manifest.permission.RECORD_AUDIO},
                    REQUEST_AUDIO_PERMISSION);
        }
    }

    private void startRecordingWithMode(boolean withAudio) {
        if (camera == null || !camera.isCaptureSessionReady()) {
            pendingRecordingStart = true;
            pendingRecordingWithAudio = withAudio;
            openIfReady();
            return;
        }
        pendingRecordingStart = false;
        camera.startRecording(withAudio);
    }

    private void promptSilentRecording() {
        new AlertDialog.Builder(this)
                .setTitle("Microphone permission denied")
                .setMessage("This video will not contain audio. Record video without audio?")
                .setPositiveButton("Record without audio", (dialog, which) -> startRecordingWithMode(false))
                .setNegativeButton("Cancel", null)
                .show();
    }

    private void updateReadouts() {
        String clipNumberText = null;
        TextView clipNumber = findViewById(R.id.clip_number);
        if (clipNumber != null && canReadCinemaMedia() && !recording) {
            int videos = 0;
            for (CinemaMediaItem item : queryCinemaMedia()) if (item.video) videos++;
            clipNumberText = String.format(Locale.US, "%03d", videos + 1);
        }
        cameraReadoutController.render(recording, recordingStartedAtMs, parseFps(),
                clipNumberText);
    }

    private void openIfReady() {
        if (!previewSurfaceReady || camera != null
                || checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) return;

        camera = new CameraController(this);
        String savedCameraId = preferences.getString(PREF_CAMERA_ID, null);
        camera.open(preview.getHolder(), savedCameraId, new CameraController.Listener() {
            @Override public void onReady() {
                runOnUiThread(() -> {
                    if (deferredLensRestoreId != null) {
                        String restoreId = deferredLensRestoreId;
                        deferredLensRestoreId = null;
                        if (camera != null && !restoreId.equals(camera.getCurrentCameraId())) {
                            if (camera.switchCamera(restoreId)) {
                                lens = camera.getLensLabel(restoreId);
                                preferences.edit().putString(PREF_CAMERA_ID, restoreId).apply();
                                refresh();
                                status.setText("RESTORING CAMERA");
                                return;
                            }
                            deferredLensRestoreId = restoreId;
                        }
                    }
                    status.setText("CAMERA READY");
                    if (!initializedCameraMode) {
                        configureInitialVideoMode();
                        initializedCameraMode = true;
                    }
                    if (camera.getSelectedVideoSize() != null) {
                        selectedSize = camera.getSelectedVideoSize();
                        resolution = CameraController.formatResolutionLabel(selectedSize);
                        fps = String.valueOf(camera.getSelectedFrameRate());
                        lens = camera.getCurrentLensLabel();
                        preferences.edit().putString(PREF_CAMERA_ID,
                                camera.getCurrentCameraId()).apply();
                        refresh();
                    }
                    adjustPreviewBounds();
                    exposureControlController.applyExposureControls();
                    exposureControlController.applyWhiteBalance();
                    applyLook();
                    exposureControlController.applyFocusControl();
                    exposureControlController.applyExposureCompensation();
                    exposureControlController.applyAeLock();
                    updateReadouts();
                    if (pendingRecordingStart && camera.isCaptureSessionReady()) {
                        boolean withAudio = pendingRecordingWithAudio;
                        pendingRecordingStart = false;
                        camera.startRecording(withAudio);
                    }
                });
            }

            @Override public void onError(String message) {
                runOnUiThread(() -> {
                    recording = false;
                    updateRecordButton();
                    if (camera != null && camera.getCurrentCameraId() != null) {
                        lens = camera.getCurrentLensLabel();
                        preferences.edit().putString(PREF_CAMERA_ID,
                                camera.getCurrentCameraId()).apply();
                        refresh();
                    }
                    status.setText("CAMERA ERROR");
                    uiHandler.removeCallbacks(timecodeTicker);
                    Toast.makeText(MainActivity.this, message, Toast.LENGTH_LONG).show();
                });
            }

            @Override public void onRecordingStarted() {
                runOnUiThread(() -> {
                    recording = true;
                    recordingStartedAtMs = SystemClock.elapsedRealtime();
                    status.setText("RECORDING");
                    ((TextView) findViewById(R.id.codec_readout)).setText("H.264");
                    updateRecordButton();
                    uiHandler.removeCallbacks(timecodeTicker);
                    uiHandler.post(timecodeTicker);
                });
            }

            @Override public void onRecordingStopped(String savedLocation) {
                runOnUiThread(() -> {
                    recording = false;
                    status.setText("CAMERA READY");
                    updateRecordButton();
                    uiHandler.removeCallbacks(timecodeTicker);
                    updateReadouts();
                    if (savedLocation != null) {
                        String destination = savedLocation.startsWith("content://")
                                ? "Movies/CinemaPro"
                                : "app-specific Movies/CinemaPro storage";
                        Toast.makeText(MainActivity.this, "Video saved to " + destination + ".",
                                Toast.LENGTH_LONG).show();
                    } else {
                        Toast.makeText(MainActivity.this, "Recording was not saved.",
                                Toast.LENGTH_LONG).show();
                    }
                    refreshClipSummary();
                });
            }

            @Override public void onImageCaptured(String savedLocation) {
                runOnUiThread(() -> {
                    status.setText(recording ? "RECORDING" : "CAMERA READY");
                    refreshClipSummary();
                    String destination = savedLocation.startsWith("content://")
                            ? "Pictures/CinemaPro" : "app-specific Pictures/CinemaPro storage";
                    Toast.makeText(MainActivity.this, "Frame saved to " + destination + ".",
                            Toast.LENGTH_LONG).show();
                });
            }

            @Override public void onImageCaptureError(String message) {
                runOnUiThread(() -> {
                    status.setText(recording ? "RECORDING" : "CAMERA READY");
                    Toast.makeText(MainActivity.this, message, Toast.LENGTH_LONG).show();
                });
            }
        });
    }

    private void configureInitialVideoMode() {
        List<Size> sizes = camera.getSupportedVideoSizes();
        if (sizes.isEmpty()) {
            resolution = "N/A";
            fps = "N/A";
            status.setText("NO VIDEO OUTPUT");
            refresh();
            Toast.makeText(this, "Camera2 did not advertise a MediaRecorder output size.",
                    Toast.LENGTH_LONG).show();
            return;
        }

        // A saved user selection wins only if this camera still advertises it.
        String savedSize = preferences.getString(PREF_VIDEO_SIZE, null);
        Size candidate = camera.findVideoSize(savedSize);
        if (candidate == null) candidate = camera.getDefaultVideoSize();
        selectedSize = candidate;

        List<Integer> supportedRates = camera.getSupportedFrameRates(selectedSize);
        int savedFps = preferences.getInt(PREF_FPS, -1);
        int chosenFps = supportedRates.contains(savedFps)
                ? savedFps : camera.getMaxFrameRate(selectedSize);

        if (chosenFps <= 0 || !camera.setVideoMode(selectedSize, chosenFps)) {
            status.setText("UNSUPPORTED VIDEO MODE");
            Toast.makeText(this, "No compatible Camera2 video frame-rate mode was found.",
                    Toast.LENGTH_LONG).show();
            return;
        }

        resolution = CameraController.formatResolutionLabel(selectedSize);
        fps = String.valueOf(chosenFps);
        persistVideoMode();
        refresh();
    }

    private void chooseResolution() {
        if (!cameraReady()) return;
        if (camera.isRecording()) {
            Toast.makeText(this, "Stop recording before changing resolution.", Toast.LENGTH_SHORT).show();
            return;
        }
        List<Size> sizes = camera.getSupportedVideoSizes();
        if (sizes.isEmpty()) {
            unsupported("Video resolutions");
            return;
        }

        String[] choices = new String[sizes.size()];
        String[] details = new String[sizes.size()];
        for (int i = 0; i < sizes.size(); i++) {
            Size size = sizes.get(i);
            choices[i] = CameraController.formatResolutionLabel(size) + "  ·  "
                    + CameraController.formatSize(size);
            List<Integer> rates = camera.getSupportedFrameRates(size);
            details[i] = rates.isEmpty() ? "No compatible frame rate advertised"
                    : "Supported recording rates: " + rates + " FPS";
        }
        final Size originalSize = selectedSize;
        final int originalFps = parseFps();
        String original = CameraController.formatResolutionLabel(originalSize) + "  ·  "
                + CameraController.formatSize(originalSize);
        showOptionPanel("RESOLUTION", choices, details, original, value -> {
            int index = indexOf(choices, value);
            if (index < 0) return;
            Size nextSize = sizes.get(index);
            List<Integer> rates = camera.getSupportedFrameRates(nextSize);
            int preferredFps = value.equals(original) ? originalFps : parseFps();
            int nextFps = rates.contains(preferredFps)
                    ? preferredFps : camera.getMaxFrameRate(nextSize);
            if (nextFps <= 0 || !camera.setVideoMode(nextSize, nextFps)) {
                Toast.makeText(this, "That resolution has no usable frame-rate mode.",
                        Toast.LENGTH_LONG).show();
                return;
            }
            selectedSize = nextSize;
            resolution = CameraController.formatResolutionLabel(nextSize);
            fps = String.valueOf(nextFps);
            persistVideoMode();
            refresh();
            adjustPreviewBounds();
            exposureControlController.adaptManualShutterForFrameRate();
        });
    }

    private void chooseFrameRate() {
        if (!cameraReady() || selectedSize == null) return;
        if (camera.isRecording()) {
            Toast.makeText(this, "Stop recording before changing frame rate.", Toast.LENGTH_SHORT).show();
            return;
        }
        List<Integer> rates = camera.getSupportedFrameRates(selectedSize);
        if (rates.isEmpty()) {
            Toast.makeText(this, "No frame rates are reported for this video size.",
                    Toast.LENGTH_LONG).show();
            return;
        }
        String[] choices = new String[rates.size()];
        String[] details = new String[rates.size()];
        for (int i = 0; i < rates.size(); i++) {
            int rate = rates.get(i);
            choices[i] = rate + " FPS";
            details[i] = "Available at " + CameraController.formatSize(selectedSize);
        }
        String original = parseFps() + " FPS";
        showOptionPanel("FRAME RATE", choices, details, original, value -> {
            int index = indexOf(choices, value);
            if (index < 0) return;
            int nextFps = rates.get(index);
            if (camera.setVideoMode(selectedSize, nextFps)) {
                fps = String.valueOf(nextFps);
                persistVideoMode();
                refresh();
                exposureControlController.adaptManualShutterForFrameRate();
            } else {
                Toast.makeText(this, "Camera2 rejected that frame-rate mode.",
                        Toast.LENGTH_LONG).show();
            }
        });
    }

    private int indexOf(String[] values, String selected) {
        if (values == null || selected == null) return -1;
        for (int i = 0; i < values.length; i++) {
            if (selected.equals(values[i])) return i;
        }
        return -1;
    }

    private void adjustPreviewBounds() {
        previewLayoutController.adjustPreviewBounds(selectedSize, preview, getSelectedAspectRatio());
    }

    private double getSelectedAspectRatio() {
        if ("4:3 (Full Sensor)".equals(aspectRatio) && camera != null) {
            double sensorRatio = camera.getSensorAspectRatio();
            if (sensorRatio > 0d) return sensorRatio;
        }
        String[] parts = aspectRatio.split(":");
        try {
            return Double.parseDouble(parts[0]) / Double.parseDouble(parts[1]);
        } catch (Exception ignored) {
            return selectedSize == null ? 16d / 9d
                    : (double) selectedSize.getWidth() / selectedSize.getHeight();
        }
    }

    private void chooseAspectRatio() {
        String[] options = new String[]{
                "16:9", "21:9", "1.59:1", "65:24", "4:3", "4:3 (Full Sensor)"
        };
        String sensorDetail = "Uses the active sensor array";
        if (camera != null && camera.getSensorAspectRatio() > 0d) {
            sensorDetail = String.format(Locale.US, "Active sensor array · %.2f:1",
                    camera.getSensorAspectRatio());
        } else {
            sensorDetail = "Sensor dimensions unavailable · uses current preview bounds";
        }
        String[] details = new String[]{
                "Widescreen framing guide",
                "Ultra-wide cinematic framing guide",
                "Classic 1.59:1 framing guide",
                "Extra-wide 65:24 framing guide",
                "Traditional 4:3 framing guide",
                sensorDetail
        };
        showOptionPanel("ASPECT RATIO", options, details, aspectRatio, value -> {
            aspectRatio = value;
            preferences.edit().putString(PREF_ASPECT_RATIO, value).apply();
            refresh();
            adjustPreviewBounds();
        });
    }

    private int parseFps() {
        try { return Integer.parseInt(fps); } catch (Exception ignored) { return -1; }
    }

    private void persistVideoMode() {
        preferences.edit()
                .putString(PREF_VIDEO_SIZE, selectedSize == null
                        ? resolution : CameraController.formatSize(selectedSize))
                .putInt(PREF_FPS, parseFps())
                .apply();
    }

    @Override public void showNotSupported(String control) {
        new AlertDialog.Builder(this)
                .setMessage(getString(R.string.control_not_supported, control))
                .setPositiveButton(android.R.string.ok, null)
                .show();
    }

    private void chooseLook() {
        if (!cameraReady()) return;
        int[] supported = camera.supportedEffectModes();
        List<String> labels = new ArrayList<>();
        List<String> details = new ArrayList<>();
        addLookOption(labels, details, supported, CaptureRequest.CONTROL_EFFECT_MODE_OFF,
                "STANDARD", "No additional Camera2 color effect");
        addLookOption(labels, details, supported, CaptureRequest.CONTROL_EFFECT_MODE_MONO,
                "MONO", "Monochrome camera effect");
        addLookOption(labels, details, supported, CaptureRequest.CONTROL_EFFECT_MODE_SEPIA,
                "SEPIA", "Warm sepia camera effect");
        addLookOption(labels, details, supported, CaptureRequest.CONTROL_EFFECT_MODE_AQUA,
                "AQUA", "Aqua-toned camera effect");
        addLookOption(labels, details, supported, CaptureRequest.CONTROL_EFFECT_MODE_NEGATIVE,
                "NEGATIVE", "Inverted colors");
        addLookOption(labels, details, supported, CaptureRequest.CONTROL_EFFECT_MODE_SOLARIZE,
                "SOLARIZE", "Solarized color effect");
        addLookOption(labels, details, supported, CaptureRequest.CONTROL_EFFECT_MODE_POSTERIZE,
                "POSTERIZE", "Reduced color levels");
        addLookOption(labels, details, supported, CaptureRequest.CONTROL_EFFECT_MODE_BLACKBOARD,
                "BLACKBOARD", "High-contrast blackboard effect");
        addLookOption(labels, details, supported, CaptureRequest.CONTROL_EFFECT_MODE_WHITEBOARD,
                "WHITEBOARD", "High-contrast whiteboard effect");
        if (labels.isEmpty()) {
            unsupported("Camera color effects");
            return;
        }
        showOptionPanel("LOOK", labels.toArray(new String[0]), details.toArray(new String[0]),
                look, value -> {
                    look = value;
                    applyLook();
                    refresh();
                });
    }

    private void addLookOption(List<String> labels, List<String> details, int[] supported,
            int mode, String label, String detail) {
        if (contains(supported, mode)) {
            labels.add(label);
            details.add(detail + " · Camera2");
        }
    }

    private void applyLook() {
        if (camera == null) return;
        int mode;
        switch (look) {
            case "MONO": mode = CaptureRequest.CONTROL_EFFECT_MODE_MONO; break;
            case "SEPIA": mode = CaptureRequest.CONTROL_EFFECT_MODE_SEPIA; break;
            case "AQUA": mode = CaptureRequest.CONTROL_EFFECT_MODE_AQUA; break;
            case "NEGATIVE": mode = CaptureRequest.CONTROL_EFFECT_MODE_NEGATIVE; break;
            case "SOLARIZE": mode = CaptureRequest.CONTROL_EFFECT_MODE_SOLARIZE; break;
            case "POSTERIZE": mode = CaptureRequest.CONTROL_EFFECT_MODE_POSTERIZE; break;
            case "BLACKBOARD": mode = CaptureRequest.CONTROL_EFFECT_MODE_BLACKBOARD; break;
            case "WHITEBOARD": mode = CaptureRequest.CONTROL_EFFECT_MODE_WHITEBOARD; break;
            default: mode = CaptureRequest.CONTROL_EFFECT_MODE_OFF; look = "STANDARD";
        }
        if (contains(camera.supportedEffectModes(), mode)) {
            camera.setColorEffectMode(mode);
        } else {
            look = "STANDARD";
            camera.setColorEffectMode(CaptureRequest.CONTROL_EFFECT_MODE_OFF);
        }
    }

    private void chooseLens() {
        if (!cameraReady()) return;
        if (camera.isRecording()) {
            Toast.makeText(this, "Stop recording before switching cameras.", Toast.LENGTH_SHORT).show();
            return;
        }
        List<String> ids = camera.getAvailableLensIds();
        if (ids.isEmpty()) {
            unsupported("Camera discovery");
            return;
        }
        String[] choices = new String[ids.size()];
        String[] details = new String[ids.size()];
        for (int i = 0; i < ids.size(); i++) {
            String id = ids.get(i);
            choices[i] = camera.getLensLabel(id);
            details[i] = camera.getLensDetails(id);
        }
        String originalId = camera.getCurrentCameraId();
        int originalIndex = ids.indexOf(originalId);
        String original = originalIndex >= 0 ? choices[originalIndex] : camera.getCurrentLensLabel();

        showOptionPanel("LENS DISCOVERY", choices, details, original, value -> {
            int index = indexOf(choices, value);
            if (index < 0) return;
            String nextId = ids.get(index);
            if (nextId.equals(camera.getCurrentCameraId())) {
                lens = camera.getLensLabel(nextId);
                refresh();
                return;
            }
            if (camera.switchCamera(nextId)) {
                lens = camera.getLensLabel(nextId);
                preferences.edit().putString(PREF_CAMERA_ID, nextId).apply();
                status.setText("SWITCHING CAMERA");
                refresh();
            } else if (restoringOptionPanel) {
                deferredLensRestoreId = nextId;
            } else {
                Toast.makeText(this, "Camera switch is unavailable while another switch is active.",
                        Toast.LENGTH_SHORT).show();
            }
        });
    }

    private String compactLensDetails(String details) {
        if (details == null || details.isEmpty()) return "Camera2 optical metadata unavailable";
        String[] lines = details.split("\\n");
        StringBuilder summary = new StringBuilder();
        for (int i = 2; i < lines.length && i < 6; i++) {
            if (summary.length() > 0) summary.append("  ·  ");
            summary.append(lines[i].trim());
        }
        return summary.length() == 0 ? "Camera2 optical metadata available" : summary.toString();
    }

    private boolean contains(int[] values, int target) {
        for (int value : values) if (value == target) return true;
        return false;
    }

    @Override public Activity activity() {
        return this;
    }

    @Override public CameraController camera() {
        return camera;
    }

    @Override public SharedPreferences preferences() {
        return preferences;
    }

    @Override public boolean recording() {
        return recording;
    }

    @Override public int frameRate() {
        return parseFps();
    }

    @Override public void setExposureStatus(String value) {
        if (status != null) status.setText(value);
    }

    @Override public boolean cameraReady() {
        if (camera == null || selectedSize == null) {
            Toast.makeText(this, "Camera is still initializing.", Toast.LENGTH_SHORT).show();
            return false;
        }
        return true;
    }

    private void captureFrame() {
        if (!cameraReady()) return;
        status.setText("GRABBING FRAME");
        camera.captureStill();
    }

    private void toggleRecording() {
        if (!cameraReady()) return;
        if (camera.isRecording()) {
            status.setText("SAVING VIDEO");
            camera.stopRecording();
        } else {
            status.setText(audioEnabled ? "CHECKING MICROPHONE" : "PREPARING RECORDING");
            beginRecording();
        }
    }

    private void updateRecordButton() {
        cameraReadoutController.updateRecordButton(recording);
    }

    private LinearLayout activeOptionPanel;
    private String activePanelOriginal;
    private String activePanelSelected;
    private String activePanelIso;
    private String activePanelShutter;
    private String deferredLensRestoreId;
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

    @Override public void showExposureOptions(String title, String[] choices, String[] details,
            String original, java.util.function.Consumer<String> result) {
        showOptionPanel(title, choices, details, original, result);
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
        String current;
        if ("RESOLUTION".equals(title) && selectedSize != null) {
            current = CameraController.formatResolutionLabel(selectedSize) + "  ·  "
                    + CameraController.formatSize(selectedSize);
        } else if ("FRAME RATE".equals(title)) {
            current = parseFps() + " FPS";
        } else if ("LENS DISCOVERY".equals(title)) {
            current = lens;
        } else if ("AUDIO RECORDING".equals(title)) {
            current = audioEnabled ? "MICROPHONE ON" : "MICROPHONE OFF";
        } else {
            current = currentControlValue(title);
        }
        return indexOf(choices, current) >= 0 ? current : fallback;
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
        if (!canReadCinemaMedia()) {
            requestPermissions(new String[]{Manifest.permission.READ_EXTERNAL_STORAGE},
                    REQUEST_STORAGE_PERMISSION);
            return;
        }

        List<CinemaMediaItem> items = queryCinemaMedia();
        clipGalleryController.show(items, currentProjectName());
    }

    private List<CinemaMediaItem> queryCinemaMedia() {
        List<CinemaMediaItem> items = new ArrayList<>();
        queryMediaCollection(items, MediaStore.Video.Media.EXTERNAL_CONTENT_URI, true);
        queryMediaCollection(items, MediaStore.Images.Media.EXTERNAL_CONTENT_URI, false);
        Collections.sort(items, (a, b) -> Long.compare(b.dateAdded, a.dateAdded));
        return items;
    }

    private void queryMediaCollection(List<CinemaMediaItem> items, Uri collection, boolean video) {
        String[] projection = new String[]{
                MediaStore.MediaColumns._ID,
                MediaStore.MediaColumns.DISPLAY_NAME,
                MediaStore.MediaColumns.MIME_TYPE,
                MediaStore.MediaColumns.DATE_ADDED
        };
        String selection;
        String[] selectionArgs;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            selection = MediaStore.MediaColumns.RELATIVE_PATH + "=?";
            selectionArgs = new String[]{(video
                    ? android.os.Environment.DIRECTORY_MOVIES
                    : android.os.Environment.DIRECTORY_PICTURES) + "/CinemaPro/"};
        } else {
            selection = MediaStore.MediaColumns.DATA + " LIKE ?";
            selectionArgs = new String[]{"%/CinemaPro/%"};
        }

        try (Cursor cursor = getContentResolver().query(collection, projection, selection,
                selectionArgs, MediaStore.MediaColumns.DATE_ADDED + " DESC")) {
            if (cursor == null) return;
            int idColumn = cursor.getColumnIndexOrThrow(MediaStore.MediaColumns._ID);
            int nameColumn = cursor.getColumnIndexOrThrow(MediaStore.MediaColumns.DISPLAY_NAME);
            int mimeColumn = cursor.getColumnIndexOrThrow(MediaStore.MediaColumns.MIME_TYPE);
            int dateColumn = cursor.getColumnIndexOrThrow(MediaStore.MediaColumns.DATE_ADDED);
            while (cursor.moveToNext()) {
                long id = cursor.getLong(idColumn);
                String name = cursor.getString(nameColumn);
                String mime = cursor.getString(mimeColumn);
                long date = cursor.getLong(dateColumn);
                Uri itemUri = Uri.withAppendedPath(collection, String.valueOf(id));
                items.add(new CinemaMediaItem(itemUri, name == null ? "Untitled" : name,
                        mime == null ? (video ? "video/mp4" : "image/jpeg") : mime,
                        date, video));
            }
        } catch (Exception e) {
            Toast.makeText(this, "Could not read Cinema Pro media: " + e.getMessage(),
                    Toast.LENGTH_LONG).show();
        }
    }

    @Override public void openMediaItem(CinemaMediaItem item) {
        try {
            Intent intent = new Intent(Intent.ACTION_VIEW);
            intent.setDataAndType(item.uri, item.mimeType);
            intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            startActivity(intent);
        } catch (Exception e) {
            Toast.makeText(this, "No app can open this file.", Toast.LENGTH_SHORT).show();
        }
    }

    private void refreshClipSummary() {
        LinearLayout reel = findViewById(R.id.clip_reel);
        HorizontalScrollView reelScroll = findViewById(R.id.clip_reel_scroll);
        if (reel == null || reelScroll == null) return;
        if (!canReadCinemaMedia()) {
            clipReelController.render(reel, reelScroll, Collections.emptyList(),
                    "STORAGE PERMISSION REQUIRED");
            return;
        }
        List<CinemaMediaItem> items = queryCinemaMedia();
        clipReelController.render(reel, reelScroll, items,
                items.isEmpty() ? "NO CLIPS RECORDED" : null);
    }

    @Override public Bitmap loadMediaThumbnail(CinemaMediaItem item) {
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                return getContentResolver().loadThumbnail(item.uri, new Size(dp(104), dp(62)), null);
            }
            long id = ContentUris.parseId(item.uri);
            return item.video
                    ? MediaStore.Video.Thumbnails.getThumbnail(getContentResolver(), id,
                            MediaStore.Video.Thumbnails.MINI_KIND, null)
                    : MediaStore.Images.Thumbnails.getThumbnail(getContentResolver(), id,
                            MediaStore.Images.Thumbnails.MINI_KIND, null);
        } catch (Exception ignored) {
            return null;
        }
    }

    @Override public int dp(float value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }

    @Override public void onRequestPermissionsResult(int request, String[] permissions, int[] results) {
        super.onRequestPermissionsResult(request, permissions, results);
        boolean granted = results.length > 0 && results[0] == PackageManager.PERMISSION_GRANTED;
        if (request == REQUEST_CAMERA_PERMISSION) {
            if (granted) {
                requestStartupPermissions();
            } else {
                pendingRecordingStart = false;
                status.setText("CAMERA PERMISSION REQUIRED");
                Toast.makeText(this, "Camera permission is required to use Cinema Pro.",
                        Toast.LENGTH_LONG).show();
            }
        } else if (request == REQUEST_STORAGE_PERMISSION) {
            if (!granted) {
                Toast.makeText(this, "Storage permission is needed to list saved files on Android 8–9.",
                        Toast.LENGTH_LONG).show();
            }
            refreshClipSummary();
            openIfReady();
        } else if (request == REQUEST_AUDIO_PERMISSION) {
            if (granted) {
                startRecordingWithMode(true);
            } else {
                promptSilentRecording();
            }
        }
    }

    @Override protected void onResume() {
        super.onResume();
        if (checkSelfPermission(Manifest.permission.CAMERA)
                == PackageManager.PERMISSION_GRANTED) {
            openIfReady();
        }
        updateReadouts();
        refreshClipSummary();
    }

    @Override protected void onPause() {
        uiHandler.removeCallbacks(timecodeTicker);
        if (camera != null) {
            camera.close();
            camera = null;
        }
        initializedCameraMode = false;
        recording = false;
        updateRecordButton();
        super.onPause();
    }

    @Override protected void onDestroy() {
        uiHandler.removeCallbacks(timecodeTicker);
        getWindow().clearFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        super.onDestroy();
    }
}
