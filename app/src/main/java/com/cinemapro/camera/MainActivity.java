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
import android.util.Range;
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
import java.util.TreeSet;

/** Cinema Pro style camera UI backed by Camera2 and MediaRecorder. */
public final class MainActivity extends Activity {
    private static final int REQUEST_CAMERA_PERMISSION = 7;
    private static final int REQUEST_AUDIO_PERMISSION = 8;
    private static final int REQUEST_STORAGE_PERMISSION = 9;
    private static final String PREFS = "cinema_camera_settings";
    private static final String PREF_VIDEO_SIZE = "video_size";
    private static final String PREF_FPS = "video_fps";
    private static final String PREF_PROJECT_NAME = "project_name";
    private static final String PREF_AUDIO_ENABLED = "audio_enabled";
    private static final String PREF_CAMERA_ID = "camera_id";
    private static final String PREF_FOCUS = "focus_mode";
    private static final String PREF_ASPECT_RATIO = "aspect_ratio";

    private CameraController camera;
    private SurfaceView preview;
    private TextView status;
    private SharedPreferences preferences;
    private Size selectedSize;

    private String resolution = "AUTO";
    private String fps = "AUTO";
    private String iso = "AUTO";
    private String shutter = "AUTO";
    private String wb = "AUTO";
    private String lens = "1×";
    private String look = "STANDARD";
    private String focus = "AF";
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

    private static final class MediaItem {
        final Uri uri;
        final String name;
        final String mimeType;
        final long dateAdded;
        final boolean video;

        MediaItem(Uri uri, String name, String mimeType, long dateAdded, boolean video) {
            this.uri = uri;
            this.name = name;
            this.mimeType = mimeType;
            this.dateAdded = dateAdded;
            this.video = video;
        }
    }

    @Override public void onCreate(Bundle saved) {
        super.onCreate(saved);
        getWindow().setFlags(1024, 1024);
        getWindow().addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        setContentView(R.layout.activity_main);

        preferences = getSharedPreferences(PREFS, MODE_PRIVATE);
        aspectRatio = preferences.getString(PREF_ASPECT_RATIO, "16:9");
        preview = findViewById(R.id.camera_preview);
        status = findViewById(R.id.status_text);
        ((TextView) findViewById(R.id.project_title)).setText(
                preferences.getString(PREF_PROJECT_NAME, "PROJECT 01"));
        findViewById(R.id.viewfinder_container).addOnLayoutChangeListener(
                (v, left, top, right, bottom, oldLeft, oldTop, oldRight, oldBottom) ->
                        adjustPreviewBounds());

        setControl(R.id.resolution_control, "Resolution", resolution, this::chooseResolution);
        setControl(R.id.fps_control, "FPS", fps, this::chooseFrameRate);
        setControl(R.id.look_control, "Look", look, this::chooseLook);
        setControl(R.id.aspect_control, "Aspect", aspectRatio, this::chooseAspectRatio);
        setControl(R.id.lens_control, "Lens", lens, this::chooseLens);
        setControl(R.id.iso_control, "ISO", iso, this::chooseIso);
        setControl(R.id.wb_control, "WB", wb, this::chooseWhiteBalance);
        setControl(R.id.shutter_control, "Shutter", shutter, this::chooseShutter);
        setControl(R.id.focus_control, "Focus", focus, this::chooseFocus);
        setControl(R.id.ev_control, "EV", evLabel, this::chooseExposureCompensation);
        setControl(R.id.ae_lock_control, "AE LOCK", aeLockLabel(), this::chooseAeLock);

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

    private void setControl(int id, String title, String value, Runnable action) {
        LinearLayout item = findViewById(id);
        ((TextView) item.findViewById(R.id.control_label)).setText(title);
        ((TextView) item.findViewById(R.id.control_value)).setText(value);
        item.setOnClickListener(v -> action.run());
    }


    private void update(int id, String value) {
        ((TextView) ((LinearLayout) findViewById(id)).findViewById(R.id.control_value)).setText(value);
    }

    private void refresh() {
        update(R.id.resolution_control, resolution);
        update(R.id.fps_control, fps);
        update(R.id.look_control, look);
        update(R.id.aspect_control, aspectRatio);
        update(R.id.lens_control, lens);
        update(R.id.iso_control, iso);
        update(R.id.wb_control, wb);
        update(R.id.shutter_control, shutter);
        update(R.id.focus_control, focus);
        update(R.id.ev_control, evLabel);
        update(R.id.ae_lock_control, aeLockLabel());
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
        TextView timecode = findViewById(R.id.timecode_text);
        if (timecode != null) {
            long elapsedMs = recording ? SystemClock.elapsedRealtime() - recordingStartedAtMs : 0L;
            setTimecodeText(elapsedMs);
        }

        TextView hdr = findViewById(R.id.hdr_readout);
        if (hdr != null) hdr.setText("HDR OFF");

        TextView codec = findViewById(R.id.codec_readout);
        if (codec != null) codec.setText("H.264");

        TextView batteryText = findViewById(R.id.battery_readout);
        if (batteryText != null) {
            Intent battery = registerReceiver(null, new IntentFilter(Intent.ACTION_BATTERY_CHANGED));
            if (battery != null) {
                int level = battery.getIntExtra("level", -1);
                int scale = battery.getIntExtra("scale", 100);
                batteryText.setText(level >= 0 && scale > 0
                        ? "BAT " + (level * 100 / scale) + "%" : "BAT --");
            } else {
                batteryText.setText("BAT --");
            }
        }

        TextView memory = findViewById(R.id.memory_readout);
        if (memory != null) {
            try {
                android.os.StatFs storage = new android.os.StatFs(getFilesDir().getAbsolutePath());
                double availableGb = storage.getAvailableBytes() / 1_000_000_000d;
                memory.setText(String.format(Locale.US, "Mem. %.1fGB", availableGb));
            } catch (Exception ignored) {
                memory.setText("Mem. --GB");
            }
        }

        TextView frameLinesReadout = findViewById(R.id.frame_lines_readout);
        if (frameLinesReadout != null) {
            View guides = findViewById(R.id.frame_lines);
            frameLinesReadout.setText("Frame Lines "
                    + (guides != null && guides.getVisibility() == View.VISIBLE
                    ? aspectRatio : "Off"));
        }

        TextView clipNumber = findViewById(R.id.clip_number);
        if (clipNumber != null && canReadCinemaMedia() && !recording) {
            int videos = 0;
            for (MediaItem item : queryCinemaMedia()) if (item.video) videos++;
            clipNumber.setText(String.format(Locale.US, "%03d", videos + 1));
        }
    }

    private void updateTimecode() {
        long elapsedMs = recording ? SystemClock.elapsedRealtime() - recordingStartedAtMs : 0L;
        setTimecodeText(elapsedMs);
    }

    private void setTimecodeText(long elapsedMs) {
        TextView timecode = findViewById(R.id.timecode_text);
        if (timecode == null) return;
        int selectedFps = Math.max(1, parseFps());
        long totalFrames = elapsedMs * selectedFps / 1000L;
        long totalSeconds = totalFrames / selectedFps;
        int frames = (int) (totalFrames % selectedFps);
        long hours = totalSeconds / 3600L;
        long minutes = (totalSeconds / 60L) % 60L;
        long seconds = totalSeconds % 60L;
        timecode.setText(String.format(Locale.US, "%02d:%02d:%02d:%02d",
                hours, minutes, seconds, frames));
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
                    applyExposureControls();
                    applyWhiteBalance();
                    applyLook();
                    applyFocusControl();
                    camera.setExposureCompensation(evSteps);
                    camera.setAeLock(aeLocked);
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
        showDiscreteSelectionOverlay("RESOLUTION", choices, details, original, value -> {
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
            adaptManualShutterForFrameRate();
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
        showDiscreteSelectionOverlay("FRAME RATE", choices, details, original, value -> {
            int index = indexOf(choices, value);
            if (index < 0) return;
            int nextFps = rates.get(index);
            if (camera.setVideoMode(selectedSize, nextFps)) {
                fps = String.valueOf(nextFps);
                persistVideoMode();
                refresh();
                adaptManualShutterForFrameRate();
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
        if (selectedSize == null) return;
        FrameLayout container = findViewById(R.id.viewfinder_container);
        if (container == null || preview == null) return;

        int availableWidth = container.getWidth()
                - container.getPaddingLeft() - container.getPaddingRight();
        int availableHeight = container.getHeight()
                - container.getPaddingTop() - container.getPaddingBottom();
        if (availableWidth <= 0 || availableHeight <= 0) return;

        double sourceRatio = (double) selectedSize.getWidth() / selectedSize.getHeight();
        int previewWidth = availableWidth;
        int previewHeight = (int) Math.round(previewWidth / sourceRatio);
        if (previewHeight > availableHeight) {
            previewHeight = availableHeight;
            previewWidth = (int) Math.round(previewHeight * sourceRatio);
        }

        preview.setLayoutParams(new FrameLayout.LayoutParams(
                previewWidth, previewHeight, Gravity.CENTER));
        updateAspectFraming(previewWidth, previewHeight);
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

    private void updateAspectFraming(int previewWidth, int previewHeight) {
        View guides = findViewById(R.id.frame_lines);
        View top = findViewById(R.id.aspect_mask_top);
        View bottom = findViewById(R.id.aspect_mask_bottom);
        View left = findViewById(R.id.aspect_mask_left);
        View right = findViewById(R.id.aspect_mask_right);
        if (guides == null || top == null || bottom == null || left == null || right == null) return;

        double sourceRatio = (double) previewWidth / previewHeight;
        double targetRatio = getSelectedAspectRatio();
        int frameWidth = previewWidth;
        int frameHeight = previewHeight;
        if (targetRatio > sourceRatio) {
            frameHeight = Math.max(1, (int) Math.round(previewWidth / targetRatio));
        } else if (targetRatio < sourceRatio) {
            frameWidth = Math.max(1, (int) Math.round(previewHeight * targetRatio));
        }

        guides.setLayoutParams(new FrameLayout.LayoutParams(frameWidth, frameHeight, Gravity.CENTER));
        int horizontalInset = Math.max(0, (previewWidth - frameWidth) / 2);
        int verticalInset = Math.max(0, (previewHeight - frameHeight) / 2);

        setAspectMask(top, previewWidth, verticalInset, Gravity.TOP | Gravity.CENTER_HORIZONTAL);
        setAspectMask(bottom, previewWidth, verticalInset, Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
        setAspectMask(left, horizontalInset, previewHeight, Gravity.LEFT | Gravity.CENTER_VERTICAL);
        setAspectMask(right, horizontalInset, previewHeight, Gravity.RIGHT | Gravity.CENTER_VERTICAL);
    }

    private void setAspectMask(View mask, int width, int height, int gravity) {
        if (width <= 0 || height <= 0) {
            mask.setVisibility(View.GONE);
            return;
        }
        mask.setLayoutParams(new FrameLayout.LayoutParams(width, height, gravity));
        mask.setVisibility(View.VISIBLE);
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
        showDiscreteSelectionOverlay("ASPECT RATIO", options, details, aspectRatio, value -> {
            aspectRatio = value;
            preferences.edit().putString(PREF_ASPECT_RATIO, value).apply();
            refresh();
            adjustPreviewBounds();
            updateReadouts();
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

    private void showNotSupported(String control) {
        new AlertDialog.Builder(this)
                .setMessage(getString(R.string.control_not_supported, control))
                .setPositiveButton(android.R.string.ok, null)
                .show();
    }

    private boolean canAdjustAutoExposure(String control, boolean supported) {
        if (!cameraReady()) return false;
        if (!supported) {
            showNotSupported(control);
            return false;
        }
        if (recording) {
            Toast.makeText(this, R.string.stop_recording_first, Toast.LENGTH_SHORT).show();
            return false;
        }
        if (!"AUTO".equals(iso)) {
            Toast.makeText(this, R.string.auto_exposure_first, Toast.LENGTH_SHORT).show();
            return false;
        }
        return true;
    }

    private void chooseExposureCompensation() {
        if (!canAdjustAutoExposure("Exposure compensation",
                camera != null && camera.supportsExposureCompensation())) return;
        Range<Integer> range = camera.exposureCompensationRange();
        float step = camera.exposureCompensationStep();
        int stride = Math.max(1, (range.getUpper() - range.getLower()) / 24);
        TreeSet<Integer> steps = new TreeSet<>();
        for (int value = 0; value <= range.getUpper(); value += stride) steps.add(value);
        for (int value = 0; value >= range.getLower(); value -= stride) steps.add(value);
        steps.add(range.getLower());
        steps.add(range.getUpper());
        java.util.Map<String, Integer> options = new java.util.LinkedHashMap<>();
        for (int value : steps) options.put(formatEv(value * step), value);
        showDiscreteSelectionOverlay("EXPOSURE", options.keySet().toArray(new String[0]), evLabel, value -> {
            Integer chosen = options.get(value);
            if (chosen == null) return;
            evSteps = chosen;
            evLabel = value;
            camera.setExposureCompensation(evSteps);
            refresh();
        });
    }

    private String formatEv(float value) {
        return value == 0f ? "0 EV" : String.format(Locale.US, "%+.1f EV", value);
    }

    private void chooseAeLock() {
        if (!canAdjustAutoExposure("AE lock", camera != null && camera.supportsAeLock())) return;
        showDiscreteSelectionOverlay("AE LOCK", new String[]{"OFF", "ON"}, aeLockLabel(), value -> {
            aeLocked = "ON".equals(value);
            camera.setAeLock(aeLocked);
            refresh();
        });
    }

    private String aeLockLabel() {
        return aeLocked ? "ON" : "OFF";
    }

    private void chooseIso() {
        if (!cameraReady()) return;
        if (!camera.supportsManualIso() || !camera.supportsManualExposure()) {
            showNotSupported("ISO");
            return;
        }
        boolean manualAvailable = camera.supportsManualIso() && camera.supportsManualExposure();
        List<String> options = new ArrayList<>();
        List<String> details = new ArrayList<>();
        options.add("AUTO");
        details.add(manualAvailable
                ? "Camera controls sensor sensitivity automatically"
                : "Manual sensor sensitivity is not advertised by this camera");

        if (manualAvailable) {
            Range<Integer> range = camera.isoRange();
            TreeSet<Integer> values = new TreeSet<>();
            int[] candidates = new int[]{50, 64, 80, 100, 125, 160, 200, 250, 320, 400,
                    500, 640, 800, 1000, 1250, 1600, 2000, 2500, 3200, 4000, 5000, 6400,
                    8000, 10000, 12800, 16000, 20000, 25600};
            for (int value : candidates) {
                if (value >= range.getLower() && value <= range.getUpper()) values.add(value);
            }
            values.add(range.getLower());
            values.add(range.getUpper());
            for (Integer value : values) {
                options.add(String.valueOf(value));
                details.add("Manual sensor sensitivity · ISO " + value);
            }
        }

        showDiscreteSelectionOverlay("ISO", options.toArray(new String[0]),
                details.toArray(new String[0]), iso, value -> {
            if ("AUTO".equals(value)) {
                iso = "AUTO";
                shutter = "AUTO";
            } else {
                iso = value;
                if ("AUTO".equals(shutter)) shutter = defaultManualShutter();
                if (shutter == null) {
                    iso = "AUTO";
                    shutter = "AUTO";
                    Toast.makeText(this, "This frame rate leaves no supported manual shutter time.",
                            Toast.LENGTH_LONG).show();
                }
            }
            applyExposureControls();
            refresh();
        });
    }

    private void chooseShutter() {
        if (!cameraReady()) return;
        if (!camera.supportsManualIso() || !camera.supportsManualExposure()) {
            showNotSupported("Shutter speed");
            return;
        }
        boolean manualAvailable = camera.supportsManualIso() && camera.supportsManualExposure();
        List<String> options = new ArrayList<>();
        List<String> details = new ArrayList<>();
        options.add("AUTO");
        details.add(manualAvailable
                ? "Automatic exposure time · camera meters each frame"
                : "Manual shutter timing is not available for this camera");

        if (manualAvailable) {
            Range<Long> range = camera.exposureRange();
            int[] denominators = new int[]{15, 24, 25, 30, 48, 50, 60, 80, 100, 120,
                    160, 200, 240, 250, 320, 400, 500, 640, 800, 1000, 1250, 1600,
                    2000, 2500, 3200, 4000, 5000, 6400, 8000};
            for (int denominator : denominators) {
                long exposureNs = 1_000_000_000L / denominator;
                long framePeriodNs = 1_000_000_000L / Math.max(1, parseFps());
                if (exposureNs >= range.getLower() && exposureNs <= range.getUpper()
                        && exposureNs <= framePeriodNs) {
                    options.add("1/" + denominator);
                    details.add("Manual exposure · frame period " + String.valueOf(parseFps()) + " FPS");
                }
            }
        }

        showDiscreteSelectionOverlay("SHUTTER SPEED", options.toArray(new String[0]),
                details.toArray(new String[0]), shutter, value -> {
            if ("AUTO".equals(value)) {
                iso = "AUTO";
                shutter = "AUTO";
            } else {
                shutter = value;
                if ("AUTO".equals(iso)) iso = defaultManualIso();
                if (iso == null) {
                    iso = "AUTO";
                    shutter = "AUTO";
                    Toast.makeText(this, "Manual ISO is unavailable on this camera.",
                            Toast.LENGTH_LONG).show();
                }
            }
            applyExposureControls();
            refresh();
        });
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
        showDiscreteSelectionOverlay("LOOK", labels.toArray(new String[0]), details.toArray(new String[0]),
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
        showLensSelectionPanel(ids);
    }

    /**
     * The Sony-style lens chooser lives inside the right-hand settings workspace.
     * It leaves the viewfinder and recording controls in place, stages a selection,
     * and switches cameras only when SET is pressed.
     */
    private void showLensSelectionPanel(List<String> ids) {
        if (camera == null || ids == null || ids.isEmpty()) return;

        LinearLayout workspace = findViewById(R.id.right_workspace);
        ScrollView settings = findViewById(R.id.settings_panel);
        LinearLayout actions = findViewById(R.id.capture_actions);
        if (activeOptionPanel != null) workspace.removeView(activeOptionPanel);

        final String originalId = camera.getCurrentCameraId();
        int selectedIndex = ids.indexOf(originalId);
        if (selectedIndex < 0) selectedIndex = 0;
        final String[] pendingCameraId = {ids.get(selectedIndex)};

        String[] choices = new String[ids.size()];
        for (int i = 0; i < ids.size(); i++) {
            choices[i] = camera.getLensLabel(ids.get(i));
        }
        for (int i = 0; i < choices.length; i++) {
            boolean duplicate = false;
            for (int j = 0; j < choices.length; j++) {
                if (i != j && choices[i].equals(choices[j])) {
                    duplicate = true;
                    break;
                }
            }
            if (duplicate) choices[i] += "  ·  ID " + ids.get(i);
        }

        activePanelOriginal = originalId == null ? "" : originalId;
        activePanelSelected = pendingCameraId[0];
        activePanelIso = iso;
        activePanelShutter = shutter;
        activePanelResult = null;

        settings.setVisibility(View.GONE);
        activeOptionPanel = new SidebarPanel();
        activeOptionPanel.setOrientation(LinearLayout.VERTICAL);
        activeOptionPanel.setBackgroundColor(android.graphics.Color.rgb(8, 9, 11));
        activeOptionPanel.setPadding(dp(8), dp(3), dp(8), dp(4));

        LinearLayout header = new LinearLayout(this);
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.setOrientation(LinearLayout.HORIZONTAL);

        TextView title = panelText("Lens", 12, "#E8E8E8");
        title.setLetterSpacing(0.02f);
        header.addView(title, new LinearLayout.LayoutParams(0, dp(36), 1f));

        LinearLayout stabiliser = new LinearLayout(this);
        stabiliser.setGravity(Gravity.CENTER_VERTICAL);
        stabiliser.setOrientation(LinearLayout.HORIZONTAL);
        TextView stabiliserLabel = panelText("Stabiliser", 9, "#A5A8AC");
        stabiliserLabel.setPadding(0, 0, dp(4), 0);
        TextView stabiliserValue = panelText("Off", 9, "#858A90");
        stabiliser.addView(stabiliserLabel);
        stabiliser.addView(stabiliserValue);
        header.addView(stabiliser, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, dp(36)));
        activeOptionPanel.addView(header);

        final View[] markers = new View[ids.size()];
        final TextView[] labels = new TextView[ids.size()];

        ScrollView list = new ScrollView(this);
        list.setFillViewport(true);
        list.setVerticalScrollBarEnabled(false);
        list.setOverScrollMode(View.OVER_SCROLL_NEVER);

        LinearLayout rows = new LinearLayout(this);
        rows.setOrientation(LinearLayout.VERTICAL);
        rows.setGravity(Gravity.CENTER);

        for (int i = 0; i < ids.size(); i++) {
            final int index = i;
            final String candidateId = ids.get(i);
            boolean selected = candidateId.equals(pendingCameraId[0]);

            LinearLayout row = new LinearLayout(this);
            row.setGravity(Gravity.CENTER);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setMinimumHeight(dp(42));
            row.setPadding(dp(4), dp(2), dp(4), dp(2));
            row.setClickable(true);
            row.setFocusable(true);

            View marker = new View(this);
            android.graphics.drawable.GradientDrawable markerShape =
                    new android.graphics.drawable.GradientDrawable();
            markerShape.setShape(android.graphics.drawable.GradientDrawable.OVAL);
            markerShape.setColor(android.graphics.Color.parseColor("#E8B64C"));
            marker.setBackground(markerShape);
            marker.setVisibility(selected ? View.VISIBLE : View.INVISIBLE);
            LinearLayout.LayoutParams markerParams = new LinearLayout.LayoutParams(dp(5), dp(5));
            markerParams.setMargins(0, 0, dp(8), 0);
            row.addView(marker, markerParams);
            markers[i] = marker;

            TextView label = panelText(choices[i], 12, selected ? "#F0F0F0" : "#858A90");
            label.setGravity(Gravity.CENTER_VERTICAL);
            label.setMaxLines(1);
            label.setEllipsize(android.text.TextUtils.TruncateAt.END);
            row.addView(label, new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT));
            labels[i] = label;

            row.setContentDescription(choices[i] + (selected ? ", selected" : ""));
            row.setOnClickListener(v -> {
                pendingCameraId[0] = candidateId;
                activePanelSelected = candidateId;
                for (int choiceIndex = 0; choiceIndex < ids.size(); choiceIndex++) {
                    boolean isSelected = ids.get(choiceIndex).equals(candidateId);
                    markers[choiceIndex].setVisibility(isSelected ? View.VISIBLE : View.INVISIBLE);
                    labels[choiceIndex].setTextColor(android.graphics.Color.parseColor(
                            isSelected ? "#F0F0F0" : "#858A90"));
                }
                boolean stabilisationAvailable =
                        camera != null && camera.supportsOpticalStabilization(candidateId);
                stabiliserValue.setText(stabilisationAvailable ? "On" : "Off");
                stabiliserValue.setTextColor(android.graphics.Color.parseColor(
                        stabilisationAvailable ? "#E8B64C" : "#858A90"));
            });

            rows.addView(row, new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, dp(46)));
        }

        list.addView(rows, new ScrollView.LayoutParams(
                ScrollView.LayoutParams.MATCH_PARENT, ScrollView.LayoutParams.MATCH_PARENT));
        activeOptionPanel.addView(list, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f));

        boolean stabilisationAvailable =
                camera.supportsOpticalStabilization(pendingCameraId[0]);
        stabiliserValue.setText(stabilisationAvailable ? "On" : "Off");
        stabiliserValue.setTextColor(android.graphics.Color.parseColor(
                stabilisationAvailable ? "#E8B64C" : "#858A90"));

        LinearLayout footer = new LinearLayout(this);
        footer.setGravity(Gravity.CENTER_VERTICAL | Gravity.RIGHT);
        footer.setOrientation(LinearLayout.HORIZONTAL);

        TextView cancel = panelText("Cancel", 11, "#C1C3C6");
        cancel.setGravity(Gravity.CENTER);
        cancel.setPadding(dp(12), 0, dp(12), 0);
        cancel.setOnClickListener(v -> cancelOptionPanel());
        footer.addView(cancel, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, dp(38)));

        TextView set = panelText("Set", 11, "#E8B64C");
        set.setGravity(Gravity.CENTER);
        set.setPadding(dp(10), 0, dp(4), 0);
        set.setOnClickListener(v -> {
            String nextId = pendingCameraId[0];
            if (nextId != null && !nextId.equals(originalId)) {
                if (camera == null || !camera.switchCamera(nextId)) {
                    Toast.makeText(this, "Camera switch is unavailable right now.",
                            Toast.LENGTH_SHORT).show();
                    return;
                }
                lens = camera.getLensLabel(nextId);
                preferences.edit().putString(PREF_CAMERA_ID, nextId).apply();
                status.setText("SWITCHING CAMERA");
            }
            closeOptionPanel();
        });
        footer.addView(set, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, dp(38)));
        activeOptionPanel.addView(footer);

        workspace.addView(activeOptionPanel, workspace.indexOfChild(actions),
                new LinearLayout.LayoutParams(-1, 0, 3.15f));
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

    private void chooseFocus() {
        if (!cameraReady()) return;
        boolean manualAvailable = camera.supportsManualFocus();
        float minimumDistance = manualAvailable ? camera.minimumFocusDistance() : 0f;
        List<String> options = new ArrayList<>();
        List<String> details = new ArrayList<>();
        options.add("AF");
        details.add(manualAvailable
                ? "Continuous autofocus using the active camera lens"
                : "Autofocus only · manual focus is not advertised");

        if (manualAvailable) {
            options.add("INFINITY");
            details.add("Manual focus fixed at infinity");
            if (minimumDistance >= 0.5f) {
                options.add("2m");
                details.add("Manual focus distance · approximately 2 metres");
            }
            if (minimumDistance >= 1.0f) {
                options.add("1m");
                details.add("Manual focus distance · approximately 1 metre");
            }
            if (minimumDistance >= 2.0f) {
                options.add("0.5m");
                details.add("Manual focus distance · approximately 0.5 metres");
            }
            if (minimumDistance >= 4.0f) {
                options.add("0.25m");
                details.add("Manual focus distance · approximately 0.25 metres");
            }
            options.add("NEAR");
            details.add("Closest advertised focus position");
        }

        showDiscreteSelectionOverlay("FOCUS", options.toArray(new String[0]), details.toArray(new String[0]),
                focus, value -> {
            focus = value;
            if ("AF".equals(value)) {
                camera.setManualFocus(false, 0f);
            } else if ("INFINITY".equals(value)) {
                camera.setManualFocus(true, 0f);
            } else if ("NEAR".equals(value)) {
                camera.setManualFocus(true, minimumDistance);
            } else {
                float meters = Float.parseFloat(value.substring(0, value.length() - 1));
                camera.setManualFocus(true, 1f / meters);
            }
            preferences.edit().putString(PREF_FOCUS, focus).apply();
            refresh();
        });
    }

    private void applyFocusControl() {
        if (camera == null) return;
        String saved = preferences.getString(PREF_FOCUS, "AF");
        if ("AF".equals(saved) || !camera.supportsManualFocus()) {
            focus = "AF";
            camera.setManualFocus(false, 0f);
            preferences.edit().putString(PREF_FOCUS, "AF").apply();
            refresh();
            return;
        }

        float minimumDistance = camera.minimumFocusDistance();
        float requestedDiopters;
        if ("INFINITY".equals(saved)) {
            requestedDiopters = 0f;
        } else if ("NEAR".equals(saved)) {
            requestedDiopters = minimumDistance;
        } else {
            try {
                float meters = Float.parseFloat(saved.substring(0, saved.length() - 1));
                requestedDiopters = 1f / meters;
            } catch (Exception ignored) {
                requestedDiopters = 0f;
                saved = "AF";
            }
        }

        // Keep the displayed selection honest when the newly selected lens has
        // a shorter manual-focus range than the previously selected lens.
        if (requestedDiopters > minimumDistance && !"NEAR".equals(saved)) {
            saved = "NEAR";
            requestedDiopters = minimumDistance;
        }
        focus = saved;
        camera.setManualFocus(!"AF".equals(focus), requestedDiopters);
        preferences.edit().putString(PREF_FOCUS, focus).apply();
        refresh();
    }

    private void chooseWhiteBalance() {
        if (!cameraReady()) return;
        int[] modes = camera.supportedAwbModes();
        List<String> choices = new ArrayList<>();
        List<String> details = new ArrayList<>();
        choices.add("AUTO");
        details.add("Camera continuously estimates scene color temperature");
        if (contains(modes, CaptureRequest.CONTROL_AWB_MODE_DAYLIGHT)) {
            choices.add("DAYLIGHT");
            details.add("Fixed daylight white-balance preset");
        }
        if (contains(modes, CaptureRequest.CONTROL_AWB_MODE_CLOUDY_DAYLIGHT)) {
            choices.add("CLOUDY");
            details.add("Warmer daylight preset for overcast conditions");
        }
        if (contains(modes, CaptureRequest.CONTROL_AWB_MODE_INCANDESCENT)) {
            choices.add("TUNGSTEN");
            details.add("Warm indoor incandescent-light preset");
        }
        if (contains(modes, CaptureRequest.CONTROL_AWB_MODE_FLUORESCENT)) {
            choices.add("FLUORESCENT");
            details.add("Fluorescent-light correction preset");
        }
        showDiscreteSelectionOverlay("WHITE BALANCE", choices.toArray(new String[0]),
                details.toArray(new String[0]), wb, value -> {
            wb = value;
            applyWhiteBalance();
            refresh();
        });
    }

    private boolean contains(int[] values, int target) {
        for (int value : values) if (value == target) return true;
        return false;
    }

    private void adaptManualShutterForFrameRate() {
        if (camera == null || "AUTO".equals(shutter)) return;
        try {
            int denominator = Integer.parseInt(shutter.substring(shutter.indexOf('/') + 1));
            long exposureNs = 1_000_000_000L / denominator;
            long framePeriodNs = 1_000_000_000L / Math.max(1, parseFps());
            if (exposureNs > framePeriodNs) {
                String safeShutter = defaultManualShutter();
                if (safeShutter == null) {
                    iso = "AUTO";
                    shutter = "AUTO";
                    camera.setManualIso(false, 400);
                    camera.setManualExposure(false, framePeriodNs);
                } else {
                    shutter = safeShutter;
                    applyExposureControls();
                }
                refresh();
                Toast.makeText(this, "Shutter adjusted to preserve the selected frame rate.",
                        Toast.LENGTH_SHORT).show();
            }
        } catch (Exception ignored) { }
    }

    private String defaultManualShutter() {
        if (camera == null || !camera.supportsManualExposure()) return null;
        Range<Long> range = camera.exposureRange();
        long framePeriod = 1_000_000_000L / Math.max(1, parseFps());
        if (framePeriod < range.getLower()) return null;
        long exposure = Math.max(range.getLower(), Math.min(range.getUpper(), framePeriod / 2L));
        exposure = Math.min(exposure, framePeriod);
        if (exposure <= 0L) return null;
        long denominator = Math.max(1L, Math.round(1_000_000_000d / exposure));
        return "1/" + denominator;
    }

    private String defaultManualIso() {
        if (camera == null || !camera.supportsManualIso()) return null;
        Range<Integer> range = camera.isoRange();
        return String.valueOf(Math.max(range.getLower(), Math.min(range.getUpper(), 400)));
    }

    private void applyExposureControls() {
        if (camera == null) return;
        boolean autoIso = "AUTO".equals(iso);
        boolean autoShutter = "AUTO".equals(shutter);
        if (autoIso || autoShutter) {
            // Camera2 manual exposure requires AE_OFF with both sensor values specified.
            // Returning either control to AUTO therefore resets the pair, rather than
            // leaving one UI value changed while the sensor remains in manual mode.
            iso = "AUTO";
            shutter = "AUTO";
            camera.setManualIso(false, 400);
            camera.setManualExposure(false, 1_000_000_000L / Math.max(1, parseFps()));
            status.setText("AUTO EXPOSURE");
            refresh();
            return;
        }

        int isoValue;
        long exposureValue;
        try {
            isoValue = Integer.parseInt(iso);
            int denominator = Integer.parseInt(shutter.substring(shutter.indexOf('/') + 1));
            exposureValue = 1_000_000_000L / denominator;
        } catch (Exception e) {
            return;
        }

        if (!camera.supportsManualIso() || !camera.supportsManualExposure()) {
            unsupported("Manual exposure");
            return;
        }
        Range<Integer> isoLimits = camera.isoRange();
        Range<Long> exposureLimits = camera.exposureRange();
        if (isoValue < isoLimits.getLower() || isoValue > isoLimits.getUpper()
                || exposureValue < exposureLimits.getLower() || exposureValue > exposureLimits.getUpper()) {
            unsupported("Selected exposure");
            return;
        }
        camera.setManualIso(true, isoValue);
        camera.setManualExposure(true, exposureValue);
        status.setText("MANUAL EXPOSURE");
    }

    private void applyWhiteBalance() {
        if (camera == null) return;
        int mode;
        switch (wb) {
            case "DAYLIGHT": mode = CaptureRequest.CONTROL_AWB_MODE_DAYLIGHT; break;
            case "CLOUDY": mode = CaptureRequest.CONTROL_AWB_MODE_CLOUDY_DAYLIGHT; break;
            case "TUNGSTEN": mode = CaptureRequest.CONTROL_AWB_MODE_INCANDESCENT; break;
            case "FLUORESCENT": mode = CaptureRequest.CONTROL_AWB_MODE_FLUORESCENT; break;
            default: mode = CaptureRequest.CONTROL_AWB_MODE_AUTO;
        }
        if (contains(camera.supportedAwbModes(), mode)) {
            camera.setWhiteBalanceMode(mode);
        } else {
            wb = "AUTO";
            camera.setWhiteBalanceMode(CaptureRequest.CONTROL_AWB_MODE_AUTO);
        }
    }

    private boolean cameraReady() {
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
        TextView button = findViewById(R.id.record_button);
        button.setText(recording ? "STOP" : "REC");
        button.setContentDescription(recording ? "Stop recording" : "Start recording");
    }

    private LinearLayout activeOptionPanel;
    private String activePanelOriginal;
    private int evSteps;
    private String evLabel = "0 EV";
    private boolean aeLocked;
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

    private void showDiscreteSelectionOverlay(String title, String[] choices, String original,
            java.util.function.Consumer<String> result) {
        showDiscreteSelectionOverlay(title, choices, null, original, result);
    }

    private void showDiscreteSelectionOverlay(String title, String[] choices, String[] details,
            String original, java.util.function.Consumer<String> result) {
        if (choices == null || choices.length == 0 || result == null) return;
        new DiscreteSelectionOverlay(this, title, choices, details, original, result).show();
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
        activePanelIso = iso;
        activePanelShutter = shutter;
        activePanelResult = result;
        settings.setVisibility(View.GONE);

        activeOptionPanel = new SidebarPanel();
        activeOptionPanel.setOrientation(LinearLayout.VERTICAL);
        activeOptionPanel.setBackgroundColor(android.graphics.Color.rgb(16, 17, 20));
        activeOptionPanel.setPadding(dp(8), dp(3), dp(8), dp(5));

        LinearLayout header = new LinearLayout(this);
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.setOrientation(LinearLayout.HORIZONTAL);
        TextView back = panelText("‹", 27, "#E8B64C");
        back.setGravity(Gravity.CENTER);
        back.setOnClickListener(v -> cancelOptionPanel());
        header.addView(back, new LinearLayout.LayoutParams(dp(34), dp(36)));
        TextView heading = panelText(title.toUpperCase(Locale.US), 12, "#E8E8E8");
        heading.setLetterSpacing(0.06f);
        header.addView(heading, new LinearLayout.LayoutParams(0, dp(36), 1));
        activeOptionPanel.addView(header);

        ScrollView list = new ScrollView(this);
        list.setFillViewport(false);
        list.setOverScrollMode(View.OVER_SCROLL_NEVER);
        LinearLayout rows = new LinearLayout(this);
        rows.setOrientation(LinearLayout.VERTICAL);
        for (int index = 0; index < choices.length; index++) {
            final String choice = choices[index];
            String detail = details != null && index < details.length && details[index] != null
                    ? details[index] : panelChoiceDescription(title, choice);
            LinearLayout row = new LinearLayout(this);
            row.setTag(choice);
            row.setOrientation(LinearLayout.VERTICAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(dp(9), dp(5), dp(7), dp(5));

            LinearLayout titleLine = new LinearLayout(this);
            titleLine.setGravity(Gravity.CENTER_VERTICAL);
            titleLine.setOrientation(LinearLayout.HORIZONTAL);
            TextView label = panelText(choice, 12, choice.equals(original) ? "#E8B64C" : "#D5D6D8");
            label.setMaxLines(1);
            label.setEllipsize(android.text.TextUtils.TruncateAt.END);
            titleLine.addView(label, new LinearLayout.LayoutParams(0, -2, 1));
            TextView marker = panelText(choice.equals(original) ? "●" : "○", 9,
                    choice.equals(original) ? "#E8B64C" : "#656A70");
            marker.setGravity(Gravity.CENTER);
            titleLine.addView(marker, new LinearLayout.LayoutParams(dp(18), -2));
            row.addView(titleLine);

            if ("FRAME RATE".equals(title)) {
                TextView subline = panelText(detail, 8, "#858A90");
                subline.setMaxLines(1);
                subline.setEllipsize(android.text.TextUtils.TruncateAt.END);
                row.addView(subline);
            }

            row.setBackgroundColor(choice.equals(original)
                    ? android.graphics.Color.rgb(5, 6, 7)
                    : android.graphics.Color.TRANSPARENT);
            if ("LENS DISCOVERY".equals(title)) {
                final String cameraSpecification = detail;
                row.setOnLongClickListener(v -> {
                    new AlertDialog.Builder(MainActivity.this)
                            .setTitle(choice + " · CAMERA2")
                            .setMessage(cameraSpecification == null || cameraSpecification.trim().isEmpty()
                                    ? "Detailed Camera2 characteristics are unavailable for this camera."
                                    : cameraSpecification)
                            .setPositiveButton("CLOSE", null)
                            .show();
                    return true;
                });
            }
            row.setOnClickListener(v -> {
                if (activePanelResult != null) activePanelResult.accept(choice);
                if (activeOptionPanel == null) return;
                refresh();
                String appliedChoice = currentPanelChoice(title, choices, choice);
                activePanelSelected = appliedChoice;
                updatePanelRowSelection(rows, appliedChoice);
            });
            rows.addView(row, new LinearLayout.LayoutParams(-1, -2));
            View divider = new View(this);
            divider.setBackgroundColor(android.graphics.Color.rgb(42, 44, 47));
            rows.addView(divider, new LinearLayout.LayoutParams(-1, dp(1)));
        }
        list.addView(rows);
        activeOptionPanel.addView(list, new LinearLayout.LayoutParams(-1, 0, 1));

        LinearLayout footer = new LinearLayout(this);
        footer.setGravity(Gravity.CENTER_VERTICAL);
        footer.setOrientation(LinearLayout.HORIZONTAL);
        TextView cancel = panelButton("CANCEL");
        cancel.setOnClickListener(v -> cancelOptionPanel());
        TextView set = panelButton("SET");
        set.setTextColor(android.graphics.Color.parseColor("#E8B64C"));
        set.setOnClickListener(v -> closeOptionPanel());
        LinearLayout.LayoutParams buttonParams = new LinearLayout.LayoutParams(0, dp(40), 1);
        buttonParams.setMargins(dp(2), dp(5), dp(2), 0);
        footer.addView(cancel, buttonParams);
        LinearLayout.LayoutParams setParams = new LinearLayout.LayoutParams(0, dp(40), 1);
        setParams.setMargins(dp(2), dp(5), dp(2), 0);
        footer.addView(set, setParams);
        activeOptionPanel.addView(footer);
        workspace.addView(activeOptionPanel, workspace.indexOfChild(actions),
                new LinearLayout.LayoutParams(-1, 0, 3.15f));
    }

    private String currentPanelChoice(String title, String[] choices, String fallback) {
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

    private String panelChoiceDescription(String title, String choice) {
        if ("Camera look".equals(title)) return "Camera2 color effect · " + choice;
        if ("Aspect ratio".equals(title)) return "Preview framing guide · " + choice;
        if ("ISO".equals(title)) return "AUTO or sensor sensitivity in ISO";
        if ("Shutter speed".equals(title)) return "Sensor exposure duration";
        if ("White balance".equals(title)) return "Camera2 automatic white-balance preset";
        if ("Focus distance".equals(title)) return "Autofocus or manual lens position";
        return "Available camera setting";
    }

    private void updatePanelRowSelection(LinearLayout rows, String selected) {
        for (int i = 0; i < rows.getChildCount(); i++) {
            View child = rows.getChildAt(i);
            if (!(child instanceof LinearLayout) || child.getTag() == null) continue;
            LinearLayout row = (LinearLayout) child;
            boolean active = selected.equals(String.valueOf(row.getTag()));
            row.setBackgroundColor(active ? android.graphics.Color.rgb(5, 6, 7)
                    : android.graphics.Color.TRANSPARENT);
            LinearLayout titleLine = (LinearLayout) row.getChildAt(0);
            TextView label = (TextView) titleLine.getChildAt(0);
            TextView marker = (TextView) titleLine.getChildAt(1);
            label.setTextColor(android.graphics.Color.parseColor(active ? "#E8B64C" : "#D5D6D8"));
            marker.setText(active ? "●" : "○");
            marker.setTextColor(android.graphics.Color.parseColor(active ? "#E8B64C" : "#656A70"));
        }
    }

    private final class SidebarPanel extends LinearLayout {
        private float downX;
        private float downY;
        private boolean trackingSwipe;

        SidebarPanel() {
            super(MainActivity.this);
        }

        @Override public boolean dispatchTouchEvent(android.view.MotionEvent event) {
            if (event.getAction() == android.view.MotionEvent.ACTION_DOWN) {
                downX = event.getX();
                downY = event.getY();
                trackingSwipe = false;
            } else if (event.getAction() == android.view.MotionEvent.ACTION_MOVE) {
                float dx = event.getX() - downX;
                float dy = event.getY() - downY;
                if (dx > dp(28) && Math.abs(dx) > Math.abs(dy) * 1.25f) {
                    if (!trackingSwipe) {
                        android.view.MotionEvent cancel = android.view.MotionEvent.obtain(event);
                        cancel.setAction(android.view.MotionEvent.ACTION_CANCEL);
                        super.dispatchTouchEvent(cancel);
                        cancel.recycle();
                    }
                    trackingSwipe = true;
                    return true;
                }
                if (trackingSwipe) return true;
            } else if (event.getAction() == android.view.MotionEvent.ACTION_UP) {
                float dx = event.getX() - downX;
                float dy = event.getY() - downY;
                if (trackingSwipe && dx > dp(48) && Math.abs(dx) > Math.abs(dy)) {
                    cancelOptionPanel();
                    trackingSwipe = false;
                    return true;
                }
                trackingSwipe = false;
            } else if (event.getAction() == android.view.MotionEvent.ACTION_CANCEL) {
                trackingSwipe = false;
            }
            return super.dispatchTouchEvent(event);
        }
    }

    private TextView panelText(String text, int size, String color) {
        TextView view = new TextView(this);
        view.setText(text);
        view.setTextSize(size);
        view.setTextColor(android.graphics.Color.parseColor(color));
        return view;
    }

    private TextView panelButton(String text) {
        TextView view = panelText(text, 11, "#BFC1C4");
        view.setGravity(Gravity.CENTER);
        view.setBackgroundColor(android.graphics.Color.rgb(5, 6, 7));
        return view;
    }

    private void cancelOptionPanel() {
        restoringOptionPanel = true;
        if (activePanelResult != null && activePanelOriginal != null && !activePanelOriginal.isEmpty()) {
            if (!activePanelOriginal.equals(activePanelSelected)) activePanelResult.accept(activePanelOriginal);
            if (!iso.equals(activePanelIso) || !shutter.equals(activePanelShutter)) {
                iso = activePanelIso;
                shutter = activePanelShutter;
                applyExposureControls();
            }
        }
        restoringOptionPanel = false;
        closeOptionPanel();
    }

    private void closeOptionPanel() {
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

    private void unsupported(String feature) {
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
                updateReadouts();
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
        showDiscreteSelectionOverlay("AUDIO RECORDING", choices, details, original, value -> {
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

        activeOptionPanel = new SidebarPanel();
        activeOptionPanel.setOrientation(LinearLayout.VERTICAL);
        activeOptionPanel.setBackgroundColor(android.graphics.Color.rgb(16, 17, 20));
        activeOptionPanel.setPadding(dp(8), dp(3), dp(8), dp(5));

        LinearLayout header = new LinearLayout(this);
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.setOrientation(LinearLayout.HORIZONTAL);
        TextView back = panelText("‹", 27, "#E8B64C");
        back.setGravity(Gravity.CENTER);
        back.setOnClickListener(v -> closeOptionPanel());
        header.addView(back, new LinearLayout.LayoutParams(dp(34), dp(36)));
        TextView title = panelText("PROJECT SETTINGS", 12, "#E8E8E8");
        header.addView(title, new LinearLayout.LayoutParams(0, dp(36), 1));
        activeOptionPanel.addView(header);

        TextView label = panelText("PROJECT NAME", 8, "#858A90");
        label.setPadding(dp(8), dp(8), 0, dp(4));
        activeOptionPanel.addView(label);
        EditText name = new EditText(this);
        name.setSingleLine(true);
        name.setTextSize(14);
        name.setTextColor(android.graphics.Color.parseColor("#E8E8E8"));
        name.setHintTextColor(android.graphics.Color.parseColor("#777C82"));
        name.setHint("Enter project name");
        name.setPadding(dp(8), dp(4), dp(8), dp(4));
        name.setBackgroundColor(android.graphics.Color.rgb(5, 6, 7));
        name.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_SENTENCES);
        name.setText(preferences.getString(PREF_PROJECT_NAME, "PROJECT 01"));
        activeOptionPanel.addView(name, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(48)));

        View spacer = new View(this);
        activeOptionPanel.addView(spacer, new LinearLayout.LayoutParams(-1, 0, 1));
        LinearLayout footer = new LinearLayout(this);
        footer.setOrientation(LinearLayout.HORIZONTAL);
        TextView cancel = panelButton("CANCEL");
        cancel.setOnClickListener(v -> closeOptionPanel());
        TextView set = panelButton("SET");
        set.setTextColor(android.graphics.Color.parseColor("#E8B64C"));
        set.setOnClickListener(v -> {
            String value = name.getText().toString().trim();
            if (value.isEmpty()) value = "PROJECT 01";
            preferences.edit().putString(PREF_PROJECT_NAME, value).apply();
            ((TextView) findViewById(R.id.project_title)).setText(value);
            closeOptionPanel();
        });
        LinearLayout.LayoutParams cancelParams = new LinearLayout.LayoutParams(0, dp(40), 1);
        cancelParams.setMargins(dp(2), dp(5), dp(2), 0);
        footer.addView(cancel, cancelParams);
        LinearLayout.LayoutParams setParams = new LinearLayout.LayoutParams(0, dp(40), 1);
        setParams.setMargins(dp(2), dp(5), dp(2), 0);
        footer.addView(set, setParams);
        activeOptionPanel.addView(footer);
        workspace.addView(activeOptionPanel, workspace.indexOfChild(actions),
                new LinearLayout.LayoutParams(-1, 0, 3.15f));
    }

    private void showClips() {
        if (!canReadCinemaMedia()) {
            requestPermissions(new String[]{Manifest.permission.READ_EXTERNAL_STORAGE},
                    REQUEST_STORAGE_PERMISSION);
            return;
        }

        List<MediaItem> items = queryCinemaMedia();
        Dialog dialog = new Dialog(this, android.R.style.Theme_Black_NoTitleBar_Fullscreen);
        View gallery = getLayoutInflater().inflate(R.layout.dialog_clip_gallery, null, false);
        dialog.setContentView(gallery);

        String projectName = preferences.getString(PREF_PROJECT_NAME, "PROJECT 01");
        ((TextView) gallery.findViewById(R.id.gallery_title))
                .setText(projectName + "  /  ALL FILES");
        ((TextView) gallery.findViewById(R.id.gallery_subtitle))
                .setText("Clips and frame grabs  ·  " + items.size());

        gallery.findViewById(R.id.gallery_back).setOnClickListener(v -> dialog.dismiss());
        gallery.findViewById(R.id.gallery_close).setOnClickListener(v -> dialog.dismiss());

        LinearLayout rows = gallery.findViewById(R.id.gallery_rows);
        TextView empty = gallery.findViewById(R.id.gallery_empty);
        View galleryScroll = gallery.findViewById(R.id.gallery_scroll);
        rows.removeAllViews();
        galleryScroll.setVisibility(items.isEmpty() ? View.GONE : View.VISIBLE);
        empty.setVisibility(items.isEmpty() ? View.VISIBLE : View.GONE);

        SimpleDateFormat dateFormat = new SimpleDateFormat("MMM d  ·  HH:mm", Locale.getDefault());
        for (int first = 0; first < items.size(); first += 2) {
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);

            for (int column = 0; column < 2; column++) {
                int index = first + column;
                if (index >= items.size()) {
                    View spacer = new View(this);
                    row.addView(spacer, new LinearLayout.LayoutParams(0, dp(112), 1f));
                    continue;
                }

                MediaItem item = items.get(index);
                View tile = getLayoutInflater().inflate(R.layout.item_clip_gallery, row, false);
                LinearLayout.LayoutParams tileParams =
                        new LinearLayout.LayoutParams(0, dp(112), 1f);
                tileParams.setMargins(dp(5), dp(5), dp(5), dp(5));
                row.addView(tile, tileParams);

                TextView clipTitle = tile.findViewById(R.id.gallery_clip_title);
                TextView clipMeta = tile.findViewById(R.id.gallery_clip_meta);
                TextView clipType = tile.findViewById(R.id.gallery_clip_duration);
                ImageView thumbnail = tile.findViewById(R.id.gallery_thumbnail);

                clipTitle.setText(item.name);
                clipMeta.setText((item.video ? "VIDEO" : "STILL FRAME")
                        + "  ·  " + dateFormat.format(new Date(item.dateAdded * 1000L)));
                clipType.setText("TAP TO OPEN");
                thumbnail.setContentDescription(
                        (item.video ? "Video thumbnail: " : "Frame thumbnail: ") + item.name);

                Bitmap bitmap = loadMediaThumbnail(item);
                if (bitmap != null) thumbnail.setImageBitmap(bitmap);
                tile.setOnClickListener(v -> {
                    dialog.dismiss();
                    openMediaItem(item);
                });
            }

            rows.addView(row, new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));
        }

        dialog.setCancelable(true);
        dialog.show();
        if (dialog.getWindow() != null) {
            dialog.getWindow().setBackgroundDrawable(
                    new ColorDrawable(android.graphics.Color.BLACK));
            dialog.getWindow().setLayout(
                    android.view.WindowManager.LayoutParams.MATCH_PARENT,
                    android.view.WindowManager.LayoutParams.MATCH_PARENT);
        }
    }

    private List<MediaItem> queryCinemaMedia() {
        List<MediaItem> items = new ArrayList<>();
        queryMediaCollection(items, MediaStore.Video.Media.EXTERNAL_CONTENT_URI, true);
        queryMediaCollection(items, MediaStore.Images.Media.EXTERNAL_CONTENT_URI, false);
        Collections.sort(items, (a, b) -> Long.compare(b.dateAdded, a.dateAdded));
        return items;
    }

    private void queryMediaCollection(List<MediaItem> items, Uri collection, boolean video) {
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
                items.add(new MediaItem(itemUri, name == null ? "Untitled" : name,
                        mime == null ? (video ? "video/mp4" : "image/jpeg") : mime,
                        date, video));
            }
        } catch (Exception e) {
            Toast.makeText(this, "Could not read Cinema Pro media: " + e.getMessage(),
                    Toast.LENGTH_LONG).show();
        }
    }

    private void openMediaItem(MediaItem item) {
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
        reel.removeAllViews();
        if (!canReadCinemaMedia()) {
            addReelEmptyState(reel, "STORAGE PERMISSION REQUIRED");
            return;
        }
        List<MediaItem> items = queryCinemaMedia();
        if (items.isEmpty()) {
            addReelEmptyState(reel, "NO CLIPS RECORDED");
            return;
        }
        int count = Math.min(items.size(), 12);
        for (int i = 0; i < count; i++) addReelItem(reel, items.get(i));
        reelScroll.post(() -> reelScroll.scrollTo(0, 0));
    }

    private void addReelEmptyState(LinearLayout reel, String message) {
        TextView empty = new TextView(this);
        empty.setText(message);
        empty.setTextColor(0xFF686D73);
        empty.setTextSize(10f);
        empty.setGravity(Gravity.CENTER_VERTICAL);
        empty.setPadding(dp(12), 0, dp(12), 0);
        reel.addView(empty, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.MATCH_PARENT));
    }

    private void addReelItem(LinearLayout reel, MediaItem item) {
        FrameLayout tile = new FrameLayout(this);
        tile.setBackgroundColor(0xFF22262A);
        tile.setContentDescription(item.name);
        ImageView thumbnail = new ImageView(this);
        thumbnail.setScaleType(ImageView.ScaleType.CENTER_CROP);
        thumbnail.setBackgroundColor(0xFF22262A);
        Bitmap bitmap = loadMediaThumbnail(item);
        if (bitmap != null) thumbnail.setImageBitmap(bitmap);
        tile.addView(thumbnail, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));

        TextView kind = new TextView(this);
        kind.setText(item.video ? "VIDEO" : "FRAME");
        kind.setTextColor(0xFFFFFFFF);
        kind.setTextSize(8f);
        kind.setLetterSpacing(0.06f);
        kind.setPadding(dp(5), dp(2), dp(5), dp(2));
        kind.setBackgroundColor(0xAA000000);
        FrameLayout.LayoutParams kindParams = new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM | Gravity.START);
        tile.addView(kind, kindParams);
        tile.setOnClickListener(v -> openMediaItem(item));

        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(dp(88), dp(46));
        params.setMargins(dp(3), dp(3), dp(3), dp(3));
        reel.addView(tile, params);
    }

    private Bitmap loadMediaThumbnail(MediaItem item) {
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                return getContentResolver().loadThumbnail(item.uri, new Size(dp(88), dp(46)), null);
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

    private int dp(float value) {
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
