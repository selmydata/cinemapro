package com.cinemapro.camera;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.SharedPreferences;
import android.content.Intent;
import android.content.IntentFilter;
import android.database.Cursor;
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

    private CameraController camera;
    private SurfaceView preview;
    private TextView status;
    private SharedPreferences preferences;
    private Size selectedSize;

    private String resolution;
    private String fps;
    private String iso;
    private String shutter;
    private String wb;
    private String lens;
    private String look;
    private String focus;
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
        resolution = getString(R.string.auto);
        fps = getString(R.string.auto);
        iso = getString(R.string.auto);
        shutter = getString(R.string.auto);
        wb = getString(R.string.auto);
        lens = getString(R.string.lens_camera);
        look = getString(R.string.standard);
        focus = getString(R.string.focus_af);
        preview = findViewById(R.id.camera_preview);
        status = findViewById(R.id.status_text);
        ((TextView) findViewById(R.id.project_title)).setText(
                preferences.getString(PREF_PROJECT_NAME, getString(R.string.project_default)));
        findViewById(R.id.viewfinder_container).addOnLayoutChangeListener(
                (v, left, top, right, bottom, oldLeft, oldTop, oldRight, oldBottom) ->
                        adjustPreviewBounds());

        setControl(R.id.resolution_control, getString(R.string.control_resolution), resolution, this::chooseResolution);
        setControl(R.id.fps_control, getString(R.string.control_fps), fps, this::chooseFrameRate);
        setControl(R.id.look_control, getString(R.string.control_look), look, this::chooseLook);
        setControl(R.id.lens_control, getString(R.string.control_lens), lens, this::chooseLens);
        setControl(R.id.iso_control, getString(R.string.control_iso), iso, this::chooseIso);
        setControl(R.id.wb_control, getString(R.string.control_wb), wb, this::chooseWhiteBalance);
        setControl(R.id.shutter_control, getString(R.string.control_shutter), shutter, this::chooseShutter);
        setControl(R.id.focus_control, getString(R.string.control_focus), focus, this::chooseFocus);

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
        update(R.id.lens_control, lens);
        update(R.id.iso_control, iso);
        update(R.id.wb_control, wb);
        update(R.id.shutter_control, shutter);
        update(R.id.focus_control, focus);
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
                .setTitle(getString(R.string.microphone_permission_denied))
                .setMessage(getString(R.string.silent_recording_question))
                .setPositiveButton(getString(R.string.record_without_audio), (dialog, which) -> startRecordingWithMode(false))
                .setNegativeButton(getString(R.string.cancel), null)
                .show();
    }

    private void updateReadouts() {
        TextView timecode = findViewById(R.id.timecode_text);
        if (timecode != null) {
            long elapsedMs = recording ? SystemClock.elapsedRealtime() - recordingStartedAtMs : 0L;
            setTimecodeText(elapsedMs);
        }

        TextView hdr = findViewById(R.id.hdr_readout);
        if (hdr != null) hdr.setText(getString(R.string.hdr_off));

        TextView codec = findViewById(R.id.codec_readout);
        if (codec != null) codec.setText(getString(R.string.codec_h264));

        TextView batteryText = findViewById(R.id.battery_readout);
        if (batteryText != null) {
            Intent battery = registerReceiver(null, new IntentFilter(Intent.ACTION_BATTERY_CHANGED));
            if (battery != null) {
                int level = battery.getIntExtra("level", -1);
                int scale = battery.getIntExtra("scale", 100);
                batteryText.setText(level >= 0 && scale > 0
                        ? getString(R.string.battery_percent, level * 100 / scale)
                        : getString(R.string.battery_unknown));
            } else {
                batteryText.setText(getString(R.string.battery_unknown));
            }
        }

        TextView memory = findViewById(R.id.memory_readout);
        if (memory != null) {
            Runtime runtime = Runtime.getRuntime();
            long usedMb = (runtime.totalMemory() - runtime.freeMemory()) / (1024L * 1024L);
            memory.setText(getString(R.string.app_memory, usedMb));
        }

        TextView clipNumber = findViewById(R.id.clip_number);
        if (clipNumber != null && canReadCinemaMedia() && !recording) {
            int videos = 0;
            for (MediaItem item : queryCinemaMedia()) if (item.video) videos++;
            clipNumber.setText(String.format(Locale.US, getString(R.string.clip_number_format), videos + 1));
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
        timecode.setText(String.format(Locale.US, getString(R.string.timecode_format),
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
                    status.setText(getString(R.string.camera_ready));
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
                    status.setText(getString(R.string.camera_error));
                    uiHandler.removeCallbacks(timecodeTicker);
                    Toast.makeText(MainActivity.this, message, Toast.LENGTH_LONG).show();
                });
            }

            @Override public void onRecordingStarted() {
                runOnUiThread(() -> {
                    recording = true;
                    recordingStartedAtMs = SystemClock.elapsedRealtime();
                    status.setText(getString(R.string.recording));
                    ((TextView) findViewById(R.id.codec_readout)).setText(getString(R.string.codec_h264));
                    updateRecordButton();
                    uiHandler.removeCallbacks(timecodeTicker);
                    uiHandler.post(timecodeTicker);
                });
            }

            @Override public void onRecordingStopped(String savedLocation) {
                runOnUiThread(() -> {
                    recording = false;
                    status.setText(getString(R.string.camera_ready));
                    updateRecordButton();
                    uiHandler.removeCallbacks(timecodeTicker);
                    updateReadouts();
                    if (savedLocation != null) {
                        String destination = savedLocation.startsWith("content://")
                                ? getString(R.string.public_movies_folder)
                                : getString(R.string.private_movies_folder);
                        Toast.makeText(MainActivity.this,
                                getString(R.string.video_saved, destination), Toast.LENGTH_LONG).show();
                    } else {
                        Toast.makeText(MainActivity.this, getString(R.string.recording_not_saved),
                                Toast.LENGTH_LONG).show();
                    }
                    refreshClipSummary();
                });
            }

            @Override public void onImageCaptured(String savedLocation) {
                runOnUiThread(() -> {
                    status.setText(getString(R.string.camera_ready));
                    refreshClipSummary();
                    String destination = savedLocation.startsWith("content://")
                            ? getString(R.string.public_pictures_folder)
                            : getString(R.string.private_pictures_folder);
                    Toast.makeText(MainActivity.this,
                            getString(R.string.frame_saved, destination), Toast.LENGTH_LONG).show();
                });
            }

            @Override public void onImageCaptureError(String message) {
                runOnUiThread(() -> {
                    status.setText(getString(R.string.camera_ready));
                    Toast.makeText(MainActivity.this, message, Toast.LENGTH_LONG).show();
                });
            }
        });
    }

    private void configureInitialVideoMode() {
        List<Size> sizes = camera.getSupportedVideoSizes();
        if (sizes.isEmpty()) {
            resolution = getString(R.string.not_available);
            fps = getString(R.string.not_available);
            status.setText(getString(R.string.no_video_output));
            refresh();
            Toast.makeText(this, getString(R.string.no_camera_video_sizes),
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
            status.setText(getString(R.string.unsupported_video_mode));
            Toast.makeText(this, getString(R.string.no_compatible_video_mode),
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
            Toast.makeText(this, getString(R.string.stop_before_resolution), Toast.LENGTH_SHORT).show();
            return;
        }
        List<Size> sizes = camera.getSupportedVideoSizes();
        if (sizes.isEmpty()) return;

        String[] labels = new String[sizes.size()];
        int selectedIndex = 0;
        for (int i = 0; i < sizes.size(); i++) {
            labels[i] = CameraController.formatResolutionLabel(sizes.get(i))
                    + "  (" + CameraController.formatSize(sizes.get(i)) + ")";
            if (sizes.get(i).equals(selectedSize)) selectedIndex = i;
        }

        new AlertDialog.Builder(this)
                .setTitle(getString(R.string.media_resolution_title))
                .setSingleChoiceItems(labels, selectedIndex, (dialog, which) -> {
                    Size nextSize = sizes.get(which);
                    List<Integer> rates = camera.getSupportedFrameRates(nextSize);
                    int nextFps = rates.contains(parseFps())
                            ? parseFps() : camera.getMaxFrameRate(nextSize);
                    if (nextFps <= 0 || !camera.setVideoMode(nextSize, nextFps)) {
                        Toast.makeText(this, getString(R.string.invalid_video_resolution),
                                Toast.LENGTH_LONG).show();
                    } else {
                        selectedSize = nextSize;
                        resolution = CameraController.formatResolutionLabel(nextSize);
                        fps = String.valueOf(nextFps);
                        persistVideoMode();
                        refresh();
                        adjustPreviewBounds();
                        adaptManualShutterForFrameRate();
                    }
                    dialog.dismiss();
                })
                .setNegativeButton(getString(R.string.cancel), null)
                .show();
    }

    private void chooseFrameRate() {
        if (!cameraReady() || selectedSize == null) return;
        if (camera.isRecording()) {
            Toast.makeText(this, getString(R.string.stop_before_fps), Toast.LENGTH_SHORT).show();
            return;
        }
        List<Integer> rates = camera.getSupportedFrameRates(selectedSize);
        if (rates.isEmpty()) {
            Toast.makeText(this, getString(R.string.no_fps_for_size),
                    Toast.LENGTH_LONG).show();
            return;
        }
        String[] labels = new String[rates.size()];
        int selectedIndex = 0;
        for (int i = 0; i < rates.size(); i++) {
            labels[i] = getString(R.string.fps_format, rates.get(i));
            if (rates.get(i) == parseFps()) selectedIndex = i;
        }
        new AlertDialog.Builder(this)
                .setTitle(getString(R.string.supported_frame_rates_title))
                .setSingleChoiceItems(labels, selectedIndex, (dialog, which) -> {
                    int nextFps = rates.get(which);
                    if (camera.setVideoMode(selectedSize, nextFps)) {
                        fps = String.valueOf(nextFps);
                        persistVideoMode();
                        refresh();
                        adaptManualShutterForFrameRate();
                    } else {
                        Toast.makeText(this, getString(R.string.camera_rejected_fps),
                                Toast.LENGTH_LONG).show();
                    }
                    dialog.dismiss();
                })
                .setNegativeButton(getString(R.string.cancel), null)
                .show();
    }

    private void adjustPreviewBounds() {
        if (selectedSize == null) return;
        FrameLayout container = findViewById(R.id.viewfinder_container);
        View guides = findViewById(R.id.frame_lines);
        if (container == null || preview == null || guides == null) return;

        int availableWidth = container.getWidth()
                - container.getPaddingLeft() - container.getPaddingRight();
        int availableHeight = container.getHeight()
                - container.getPaddingTop() - container.getPaddingBottom();
        if (availableWidth <= 0 || availableHeight <= 0) return;

        double aspectRatio = (double) selectedSize.getWidth() / selectedSize.getHeight();
        int previewWidth = availableWidth;
        int previewHeight = (int) Math.round(previewWidth / aspectRatio);
        if (previewHeight > availableHeight) {
            previewHeight = availableHeight;
            previewWidth = (int) Math.round(previewHeight * aspectRatio);
        }

        FrameLayout.LayoutParams previewParams =
                new FrameLayout.LayoutParams(previewWidth, previewHeight, Gravity.CENTER);
        FrameLayout.LayoutParams guideParams =
                new FrameLayout.LayoutParams(previewWidth, previewHeight, Gravity.CENTER);
        preview.setLayoutParams(previewParams);
        guides.setLayoutParams(guideParams);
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

    private void chooseIso() {
        if (!cameraReady() || !camera.supportsManualIso()) {
            unsupported(getString(R.string.feature_manual_iso));
            return;
        }
        Range<Integer> range = camera.isoRange();
        TreeSet<Integer> values = new TreeSet<>();
        int[] candidates = new int[]{50, 64, 80, 100, 125, 160, 200, 250, 320, 400,
                500, 640, 800, 1000, 1250, 1600, 2000, 2500, 3200, 4000, 5000, 6400,
                8000, 10000, 12800, 16000, 20000, 25600};
        for (int value : candidates) if (value >= range.getLower() && value <= range.getUpper()) values.add(value);
        values.add(range.getLower());
        values.add(range.getUpper());
        List<String> options = new ArrayList<>();
        options.add(getString(R.string.auto));
        for (Integer value : values) options.add(String.valueOf(value));
        pick(getString(R.string.iso_title), options.toArray(new String[0]), value -> {
            if (getString(R.string.auto).equals(value)) {
                iso = getString(R.string.auto);
                shutter = getString(R.string.auto);
            } else {
                iso = value;
                if (getString(R.string.auto).equals(shutter)) shutter = defaultManualShutter();
                if (shutter == null) {
                    iso = getString(R.string.auto);
                    shutter = getString(R.string.auto);
                    Toast.makeText(this, getString(R.string.no_manual_shutter_for_fps),
                            Toast.LENGTH_LONG).show();
                }
            }
            applyExposureControls();
            refresh();
        });
    }

    private void chooseShutter() {
        if (!cameraReady() || !camera.supportsManualExposure()) {
            unsupported(getString(R.string.feature_manual_shutter));
            return;
        }
        Range<Long> range = camera.exposureRange();
        int[] denominators = new int[]{15, 24, 25, 30, 48, 50, 60, 80, 100, 120,
                160, 200, 240, 250, 320, 400, 500, 640, 800, 1000, 1250, 1600,
                2000, 2500, 3200, 4000, 5000, 6400, 8000};
        List<String> options = new ArrayList<>();
        options.add(getString(R.string.auto));
        for (int denominator : denominators) {
            long exposureNs = 1_000_000_000L / denominator;
            long framePeriodNs = 1_000_000_000L / Math.max(1, parseFps());
            if (exposureNs >= range.getLower() && exposureNs <= range.getUpper()
                    && exposureNs <= framePeriodNs) {
                options.add("1/" + denominator);
            }
        }
        pick(getString(R.string.shutter_title), options.toArray(new String[0]), value -> {
            if (getString(R.string.auto).equals(value)) {
                iso = getString(R.string.auto);
                shutter = getString(R.string.auto);
            } else {
                shutter = value;
                if (getString(R.string.auto).equals(iso)) iso = defaultManualIso();
                if (iso == null) {
                    iso = getString(R.string.auto);
                    shutter = getString(R.string.auto);
                    Toast.makeText(this, getString(R.string.manual_iso_unavailable),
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
        if (contains(supported, CaptureRequest.CONTROL_EFFECT_MODE_OFF)) labels.add(getString(R.string.standard));
        if (contains(supported, CaptureRequest.CONTROL_EFFECT_MODE_MONO)) labels.add(getString(R.string.look_mono));
        if (contains(supported, CaptureRequest.CONTROL_EFFECT_MODE_SEPIA)) labels.add(getString(R.string.look_sepia));
        if (contains(supported, CaptureRequest.CONTROL_EFFECT_MODE_AQUA)) labels.add(getString(R.string.look_aqua));
        if (contains(supported, CaptureRequest.CONTROL_EFFECT_MODE_NEGATIVE)) labels.add(getString(R.string.look_negative));
        if (contains(supported, CaptureRequest.CONTROL_EFFECT_MODE_SOLARIZE)) labels.add(getString(R.string.look_solarize));
        if (contains(supported, CaptureRequest.CONTROL_EFFECT_MODE_POSTERIZE)) labels.add(getString(R.string.look_posterize));
        if (labels.isEmpty()) {
            unsupported(getString(R.string.camera_color_effects));
            return;
        }
        pick(getString(R.string.camera_look), labels.toArray(new String[0]), value -> {
            look = value;
            applyLook();
            refresh();
        });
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
            default: mode = CaptureRequest.CONTROL_EFFECT_MODE_OFF; look = getString(R.string.standard);
        }
        if (contains(camera.supportedEffectModes(), mode)) {
            camera.setColorEffectMode(mode);
        } else {
            look = getString(R.string.standard);
            camera.setColorEffectMode(CaptureRequest.CONTROL_EFFECT_MODE_OFF);
        }
    }

    private void chooseLens() {
        if (!cameraReady()) return;
        if (camera.isRecording()) {
            Toast.makeText(this, getString(R.string.stop_before_lens_switch), Toast.LENGTH_SHORT).show();
            return;
        }
        List<String> ids = camera.getAvailableLensIds();
        if (ids.isEmpty()) {
            unsupported(getString(R.string.camera_switching));
            return;
        }
        String[] labels = new String[ids.size()];
        int selected = 0;
        for (int i = 0; i < ids.size(); i++) {
            labels[i] = camera.getLensLabel(ids.get(i));
            if (ids.get(i).equals(camera.getCurrentCameraId())) selected = i;
        }
        new AlertDialog.Builder(this).setTitle(getString(R.string.camera_lens))
                .setItems(labels, (dialog, which) -> {
                    String nextId = ids.get(which);
                    if (camera.switchCamera(nextId)) {
                        lens = labels[which];
                        status.setText(getString(R.string.switching_camera));
                        refresh();
                    } else {
                        Toast.makeText(this, getString(R.string.lens_switch_rejected),
                                Toast.LENGTH_LONG).show();
                    }
                }).setNegativeButton(getString(R.string.cancel), null).show();
    }

    private void chooseFocus() {
        if (!cameraReady()) return;
        if (!camera.supportsManualFocus()) {
            unsupported(getString(R.string.manual_focus));
            return;
        }
        float minimumDistance = camera.minimumFocusDistance();
        List<String> options = new ArrayList<>();
        options.add(getString(R.string.focus_af));
        options.add(getString(R.string.infinity));
        if (minimumDistance >= 0.5f) options.add(getString(R.string.focus_2m));
        if (minimumDistance >= 1.0f) options.add(getString(R.string.focus_1m));
        if (minimumDistance >= 2.0f) options.add(getString(R.string.focus_half_meter));
        if (minimumDistance >= 4.0f) options.add(getString(R.string.focus_quarter_meter));
        options.add(getString(R.string.near));
        pick(getString(R.string.focus_distance), options.toArray(new String[0]), value -> {
            focus = value;
            if (getString(R.string.focus_af).equals(value)) {
                camera.setManualFocus(false, 0f);
            } else if (getString(R.string.infinity).equals(value)) {
                camera.setManualFocus(true, 0f);
            } else if (getString(R.string.near).equals(value)) {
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
        String saved = preferences.getString(PREF_FOCUS, getString(R.string.focus_af));
        if (getString(R.string.focus_af).equals(saved) || !camera.supportsManualFocus()) {
            focus = getString(R.string.focus_af);
            camera.setManualFocus(false, 0f);
            preferences.edit().putString(PREF_FOCUS, getString(R.string.focus_af)).apply();
            refresh();
            return;
        }

        float minimumDistance = camera.minimumFocusDistance();
        float requestedDiopters;
        if (getString(R.string.infinity).equals(saved)) {
            requestedDiopters = 0f;
        } else if (getString(R.string.near).equals(saved)) {
            requestedDiopters = minimumDistance;
        } else {
            try {
                float meters = Float.parseFloat(saved.substring(0, saved.length() - 1));
                requestedDiopters = 1f / meters;
            } catch (Exception ignored) {
                requestedDiopters = 0f;
                saved = getString(R.string.focus_af);
            }
        }

        // Keep the displayed selection honest when the newly selected lens has
        // a shorter manual-focus range than the previously selected lens.
        if (requestedDiopters > minimumDistance && !getString(R.string.near).equals(saved)) {
            saved = getString(R.string.near);
            requestedDiopters = minimumDistance;
        }
        focus = saved;
        camera.setManualFocus(!getString(R.string.focus_af).equals(focus), requestedDiopters);
        preferences.edit().putString(PREF_FOCUS, focus).apply();
        refresh();
    }

    private void chooseWhiteBalance() {
        if (!cameraReady()) return;
        int[] modes = camera.supportedAwbModes();
        List<String> choices = new ArrayList<>();
        choices.add(getString(R.string.auto));
        if (contains(modes, CaptureRequest.CONTROL_AWB_MODE_DAYLIGHT)) choices.add(getString(R.string.white_balance_daylight));
        if (contains(modes, CaptureRequest.CONTROL_AWB_MODE_CLOUDY_DAYLIGHT)) choices.add(getString(R.string.white_balance_cloudy));
        if (contains(modes, CaptureRequest.CONTROL_AWB_MODE_INCANDESCENT)) choices.add(getString(R.string.white_balance_tungsten));
        if (contains(modes, CaptureRequest.CONTROL_AWB_MODE_FLUORESCENT)) choices.add(getString(R.string.white_balance_fluorescent));
        pick(getString(R.string.white_balance_title), choices.toArray(new String[0]), value -> {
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
        if (camera == null || getString(R.string.auto).equals(shutter)) return;
        try {
            int denominator = Integer.parseInt(shutter.substring(shutter.indexOf('/') + 1));
            long exposureNs = 1_000_000_000L / denominator;
            long framePeriodNs = 1_000_000_000L / Math.max(1, parseFps());
            if (exposureNs > framePeriodNs) {
                String safeShutter = defaultManualShutter();
                if (safeShutter == null) {
                    iso = getString(R.string.auto);
                    shutter = getString(R.string.auto);
                    camera.setManualIso(false, 400);
                    camera.setManualExposure(false, framePeriodNs);
                } else {
                    shutter = safeShutter;
                    applyExposureControls();
                }
                refresh();
                Toast.makeText(this, getString(R.string.shutter_adjusted),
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
        boolean autoIso = getString(R.string.auto).equals(iso);
        boolean autoShutter = getString(R.string.auto).equals(shutter);
        if (autoIso || autoShutter) {
            // Camera2 manual exposure requires AE_OFF with both sensor values specified.
            // Returning either control to AUTO therefore resets the pair, rather than
            // leaving one UI value changed while the sensor remains in manual mode.
            iso = getString(R.string.auto);
            shutter = getString(R.string.auto);
            camera.setManualIso(false, 400);
            camera.setManualExposure(false, 1_000_000_000L / Math.max(1, parseFps()));
            status.setText(getString(R.string.auto_exposure));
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
            unsupported(getString(R.string.feature_manual_exposure));
            return;
        }
        Range<Integer> isoLimits = camera.isoRange();
        Range<Long> exposureLimits = camera.exposureRange();
        if (isoValue < isoLimits.getLower() || isoValue > isoLimits.getUpper()
                || exposureValue < exposureLimits.getLower() || exposureValue > exposureLimits.getUpper()) {
            unsupported(getString(R.string.selected_exposure));
            return;
        }
        camera.setManualIso(true, isoValue);
        camera.setManualExposure(true, exposureValue);
        status.setText(getString(R.string.manual_exposure));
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
            wb = getString(R.string.auto);
            camera.setWhiteBalanceMode(CaptureRequest.CONTROL_AWB_MODE_AUTO);
        }
    }

    private boolean cameraReady() {
        if (camera == null || selectedSize == null) {
            Toast.makeText(this, getString(R.string.camera_initializing), Toast.LENGTH_SHORT).show();
            return false;
        }
        return true;
    }

    private void captureFrame() {
        if (!cameraReady()) return;
        if (camera.isRecording()) {
            Toast.makeText(this, getString(R.string.stop_before_frame_grab), Toast.LENGTH_SHORT).show();
            return;
        }
        status.setText(getString(R.string.grabbing_frame));
        camera.captureStill();
    }

    private void toggleRecording() {
        if (!cameraReady()) return;
        if (camera.isRecording()) {
            status.setText(getString(R.string.saving_video));
            camera.stopRecording();
        } else {
            status.setText(audioEnabled ? getString(R.string.checking_microphone) : getString(R.string.preparing_recording));
            beginRecording();
        }
    }

    private void updateRecordButton() {
        TextView button = findViewById(R.id.record_button);
        button.setText(recording ? getString(R.string.record_button_stop) : getString(R.string.record_button_start));
        button.setContentDescription(recording ? getString(R.string.stop_recording) : getString(R.string.start_recording));
    }

    private void pick(String title, String[] choices, java.util.function.Consumer<String> result) {
        new AlertDialog.Builder(this).setTitle(title)
                .setItems(choices, (dialog, which) -> result.accept(choices[which])).show();
    }

    private void unsupported(String feature) {
        status.setText(getString(R.string.unsupported));
        Toast.makeText(this, getString(R.string.feature_not_supported, feature),
                Toast.LENGTH_LONG).show();
    }

    private void showMenu() {
        pick(getString(R.string.cinema_pro_menu), new String[]{getString(R.string.project_settings), getString(R.string.cinema_library),
                getString(R.string.frame_lines), getString(R.string.audio_recording)}, value -> {
            if (getString(R.string.project_settings).equals(value)) showProject();
            else if (getString(R.string.cinema_library).equals(value)) showClips();
            else if (getString(R.string.frame_lines).equals(value)) {
                View lines = findViewById(R.id.frame_lines);
                lines.setVisibility(lines.getVisibility() == View.VISIBLE ? View.GONE : View.VISIBLE);
            } else if (getString(R.string.audio_recording).equals(value)) {
                showAudioSettings();
            }
        });
    }

    private void showAudioSettings() {
        String[] choices = new String[]{getString(R.string.microphone_on), getString(R.string.microphone_off)};
        int selected = audioEnabled ? 0 : 1;
        new AlertDialog.Builder(this).setTitle(getString(R.string.audio_recording))
                .setSingleChoiceItems(choices, selected, (dialog, which) -> {
                    audioEnabled = which == 0;
                    preferences.edit().putBoolean(PREF_AUDIO_ENABLED, audioEnabled).apply();
                    Toast.makeText(this, audioEnabled ? getString(R.string.audio_enabled_message) :
                            getString(R.string.audio_disabled_message), Toast.LENGTH_SHORT).show();
                    dialog.dismiss();
                }).setNegativeButton(getString(R.string.close), null).show();
    }

    private void showProject() {
        String currentName = preferences.getString(PREF_PROJECT_NAME, getString(R.string.project_default));
        EditText name = new EditText(this);
        name.setSingleLine(true);
        name.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_SENTENCES);
        name.setText(currentName);
        new AlertDialog.Builder(this).setTitle(getString(R.string.project_settings))
                .setView(name)
                .setPositiveButton(getString(R.string.save_name), (dialog, which) -> {
                    String value = name.getText().toString().trim();
                    if (value.isEmpty()) value = getString(R.string.project_default);
                    preferences.edit().putString(PREF_PROJECT_NAME, value).apply();
                    ((TextView) findViewById(R.id.project_title)).setText(value);
                })
                .setNeutralButton(getString(R.string.resolution), (dialog, which) -> chooseResolution())
                .setNegativeButton(getString(R.string.frame_rate), (dialog, which) -> chooseFrameRate())
                .show();
    }

    private void showClips() {
        if (!canReadCinemaMedia()) {
            requestPermissions(new String[]{Manifest.permission.READ_EXTERNAL_STORAGE},
                    REQUEST_STORAGE_PERMISSION);
            return;
        }
        List<MediaItem> items = queryCinemaMedia();
        if (items.isEmpty()) {
            new AlertDialog.Builder(this)
                    .setTitle(getString(R.string.all_files_title))
                    .setMessage(getString(R.string.no_media_found))
                    .setPositiveButton(getString(R.string.ok), null)
                    .show();
            return;
        }

        SimpleDateFormat dateFormat = new SimpleDateFormat(getString(R.string.media_date_format), Locale.getDefault());
        String[] labels = new String[items.size()];
        for (int i = 0; i < items.size(); i++) {
            MediaItem item = items.get(i);
            String kind = item.video ? getString(R.string.video_kind) : getString(R.string.frame_kind);
            labels[i] = kind + "   " + item.name + "   ·   " +
                    dateFormat.format(new Date(item.dateAdded * 1000L));
        }
        new AlertDialog.Builder(this)
                .setTitle(getString(R.string.all_files_count, items.size()))
                .setItems(labels, (dialog, which) -> openMediaItem(items.get(which)))
                .setNegativeButton(getString(R.string.close), null)
                .setNeutralButton(getString(R.string.refresh), (dialog, which) -> showClips())
                .show();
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
                items.add(new MediaItem(itemUri, name == null ? getString(R.string.untitled) : name,
                        mime == null ? (video ? getString(R.string.video_mime)
                                : getString(R.string.image_mime)) : mime,
                        date, video));
            }
        } catch (Exception e) {
            Toast.makeText(this, getString(R.string.could_not_read_media, e.getMessage()),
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
            Toast.makeText(this, getString(R.string.no_app_to_open_media), Toast.LENGTH_SHORT).show();
        }
    }

    private void refreshClipSummary() {
        TextView summary = findViewById(R.id.empty_clips);
        if (summary == null) return;
        if (!canReadCinemaMedia()) {
            summary.setText(getString(R.string.storage_permission_required));
            return;
        }
        List<MediaItem> items = queryCinemaMedia();
        summary.setText(items.isEmpty() ? getString(R.string.no_clips)
                : getString(R.string.file_count_label, items.size()));
    }

    @Override public void onRequestPermissionsResult(int request, String[] permissions, int[] results) {
        super.onRequestPermissionsResult(request, permissions, results);
        boolean granted = results.length > 0 && results[0] == PackageManager.PERMISSION_GRANTED;
        if (request == REQUEST_CAMERA_PERMISSION) {
            if (granted) {
                requestStartupPermissions();
            } else {
                pendingRecordingStart = false;
                status.setText(getString(R.string.camera_permission_required));
                Toast.makeText(this, getString(R.string.camera_permission_message),
                        Toast.LENGTH_LONG).show();
            }
        } else if (request == REQUEST_STORAGE_PERMISSION) {
            if (!granted) {
                Toast.makeText(this, getString(R.string.storage_permission_message),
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
