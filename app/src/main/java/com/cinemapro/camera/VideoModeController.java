package com.cinemapro.camera;

import android.content.SharedPreferences;
import android.hardware.camera2.CaptureRequest;
import android.util.Size;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.TreeSet;

/**
 * Owns video-mode selection and optical options while delegating presentation
 * and the Camera2 engine to the existing activity and CameraController.
 */
final class VideoModeController {
    interface Host {
        void showVideoOptionPanel(String title, String[] choices, String[] details,
                String original, java.util.function.Consumer<String> result);
        void refresh();
        void adjustVideoPreviewBounds();
        void onVideoFrameRateChanged();
        void setVideoModeStatus(String message);
        void showVideoModeToast(String message, int duration);
        void showVideoModeUnsupported(String feature);
        boolean isRestoringOptionPanel();
    }

    private static final String PREF_VIDEO_SIZE = "video_size";
    private static final String PREF_FPS = "video_fps";
    private static final String PREF_CAMERA_ID = "camera_id";
    private static final String PREF_ASPECT_RATIO = "aspect_ratio";

    private final SharedPreferences preferences;
    private final Host host;

    private CameraController camera;
    private Size selectedSize;
    private String resolution = "AUTO";
    private String fps = "AUTO";
    private String lens = "1×";
    private String look = "STANDARD";
    private String aspectRatio;
    private String deferredLensRestoreId;
    private boolean initializedCameraMode;

    VideoModeController(SharedPreferences preferences, Host host) {
        this.preferences = preferences;
        this.host = host;
        aspectRatio = preferences.getString(PREF_ASPECT_RATIO, "16:9");
    }

    void setCamera(CameraController camera) {
        this.camera = camera;
        if (camera == null) initializedCameraMode = false;
    }

    String getPreferredCameraId() {
        return preferences.getString(PREF_CAMERA_ID, null);
    }

    Size getSelectedSize() {
        return selectedSize;
    }

    String getResolution() {
        return resolution;
    }

    String getFrameRateLabel() {
        return fps;
    }

    String getLens() {
        return lens;
    }

    String getLook() {
        return look;
    }

    String getAspectRatio() {
        return aspectRatio;
    }

    int parseFrameRate() {
        try {
            return Integer.parseInt(fps);
        } catch (Exception ignored) {
            return -1;
        }
    }

    String currentPanelChoice(String title, String[] choices, String fallback) {
        String current;
        if ("RESOLUTION".equals(title) && selectedSize != null) {
            current = CameraController.formatResolutionLabel(selectedSize) + "  ·  "
                    + CameraController.formatSize(selectedSize);
        } else if ("FRAME RATE".equals(title)) {
            current = parseFrameRate() + " FPS";
        } else if ("LENS DISCOVERY".equals(title)) {
            current = lens;
        } else {
            return fallback;
        }
        return indexOf(choices, current) >= 0 ? current : fallback;
    }

    boolean restoreDeferredLensIfNeeded() {
        if (deferredLensRestoreId == null) return false;
        String restoreId = deferredLensRestoreId;
        deferredLensRestoreId = null;
        if (camera != null && !restoreId.equals(camera.getCurrentCameraId())) {
            if (camera.switchCamera(restoreId)) {
                lens = camera.getLensLabel(restoreId);
                preferences.edit().putString(PREF_CAMERA_ID, restoreId).apply();
                host.refresh();
                host.setVideoModeStatus("RESTORING CAMERA");
                return true;
            }
            deferredLensRestoreId = restoreId;
        }
        return false;
    }

    void configureInitialVideoModeIfNeeded() {
        if (initializedCameraMode) return;
        configureInitialVideoMode();
        initializedCameraMode = true;
    }

    private void configureInitialVideoMode() {
        if (camera == null) return;
        List<Size> sizes = camera.getSupportedVideoSizes();
        if (sizes.isEmpty()) {
            resolution = "N/A";
            fps = "N/A";
            host.setVideoModeStatus("NO VIDEO OUTPUT");
            host.refresh();
            host.showVideoModeToast(
                    "Camera2 did not advertise a MediaRecorder output size.", Toast.LENGTH_LONG);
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
            host.setVideoModeStatus("UNSUPPORTED VIDEO MODE");
            host.showVideoModeToast(
                    "No compatible Camera2 video frame-rate mode was found.", Toast.LENGTH_LONG);
            return;
        }

        resolution = CameraController.formatResolutionLabel(selectedSize);
        fps = String.valueOf(chosenFps);
        persistVideoMode();
        host.refresh();
    }

    void syncFromCamera() {
        if (camera == null || camera.getSelectedVideoSize() == null) return;
        selectedSize = camera.getSelectedVideoSize();
        resolution = CameraController.formatResolutionLabel(selectedSize);
        fps = String.valueOf(camera.getSelectedFrameRate());
        lens = camera.getCurrentLensLabel();
        persistCurrentCameraId();
        host.refresh();
    }

    void syncCurrentLens() {
        if (camera == null || camera.getCurrentCameraId() == null) return;
        lens = camera.getCurrentLensLabel();
        persistCurrentCameraId();
        host.refresh();
    }

    private void persistCurrentCameraId() {
        if (camera == null || camera.getCurrentCameraId() == null) return;
        preferences.edit().putString(PREF_CAMERA_ID, camera.getCurrentCameraId()).apply();
    }

    void chooseResolution() {
        if (!cameraReady()) return;
        if (camera.isRecording()) {
            host.showVideoModeToast(
                    "Stop recording before changing resolution.", Toast.LENGTH_SHORT);
            return;
        }
        List<Size> sizes = camera.getSupportedVideoSizes();
        if (sizes.isEmpty()) {
            host.showVideoModeUnsupported("Video resolutions");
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
        final int originalFps = parseFrameRate();
        String original = CameraController.formatResolutionLabel(originalSize) + "  ·  "
                + CameraController.formatSize(originalSize);
        host.showVideoOptionPanel("RESOLUTION", choices, details, original, value -> {
            int index = indexOf(choices, value);
            if (index < 0) return;
            Size nextSize = sizes.get(index);
            List<Integer> rates = camera.getSupportedFrameRates(nextSize);
            int preferredFps = value.equals(original) ? originalFps : parseFrameRate();
            int nextFps = rates.contains(preferredFps)
                    ? preferredFps : camera.getMaxFrameRate(nextSize);
            if (nextFps <= 0 || !camera.setVideoMode(nextSize, nextFps)) {
                host.showVideoModeToast(
                        "That resolution has no usable frame-rate mode.", Toast.LENGTH_LONG);
                return;
            }
            selectedSize = nextSize;
            resolution = CameraController.formatResolutionLabel(nextSize);
            fps = String.valueOf(nextFps);
            persistVideoMode();
            host.refresh();
            host.adjustVideoPreviewBounds();
            host.onVideoFrameRateChanged();
        });
    }

    void chooseFrameRate() {
        if (!cameraReady() || selectedSize == null) return;
        if (camera.isRecording()) {
            host.showVideoModeToast(
                    "Stop recording before changing frame rate.", Toast.LENGTH_SHORT);
            return;
        }
        List<Integer> rates = camera.getSupportedFrameRates(selectedSize);
        if (rates.isEmpty()) {
            host.showVideoModeToast(
                    "No frame rates are reported for this video size.", Toast.LENGTH_LONG);
            return;
        }
        String[] choices = new String[rates.size()];
        String[] details = new String[rates.size()];
        for (int i = 0; i < rates.size(); i++) {
            int rate = rates.get(i);
            choices[i] = rate + " FPS";
            details[i] = "Available at " + CameraController.formatSize(selectedSize);
        }
        String original = parseFrameRate() + " FPS";
        host.showVideoOptionPanel("FRAME RATE", choices, details, original, value -> {
            int index = indexOf(choices, value);
            if (index < 0) return;
            int nextFps = rates.get(index);
            if (camera.setVideoMode(selectedSize, nextFps)) {
                fps = String.valueOf(nextFps);
                persistVideoMode();
                host.refresh();
                host.onVideoFrameRateChanged();
            } else {
                host.showVideoModeToast(
                        "Camera2 rejected that frame-rate mode.", Toast.LENGTH_LONG);
            }
        });
    }

    void chooseAspectRatio() {
        String[] options = new String[]{
                "16:9", "21:9", "1.59:1", "65:24", "4:3", "4:3 (Full Sensor)"
        };
        String sensorDetail;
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
        host.showVideoOptionPanel("ASPECT RATIO", options, details, aspectRatio, value -> {
            aspectRatio = value;
            preferences.edit().putString(PREF_ASPECT_RATIO, value).apply();
            host.refresh();
            host.adjustVideoPreviewBounds();
        });
    }

    double getSelectedAspectRatio() {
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

    void chooseLook() {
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
            host.showVideoModeUnsupported("Camera color effects");
            return;
        }
        host.showVideoOptionPanel("LOOK", labels.toArray(new String[0]),
                details.toArray(new String[0]), look, value -> {
                    look = value;
                    applyLook();
                    host.refresh();
                });
    }

    private void addLookOption(List<String> labels, List<String> details, int[] supported,
            int mode, String label, String detail) {
        if (contains(supported, mode)) {
            labels.add(label);
            details.add(detail + " · Camera2");
        }
    }

    void applyLook() {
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

    void chooseLens() {
        if (!cameraReady()) return;
        if (camera.isRecording()) {
            host.showVideoModeToast(
                    "Stop recording before switching cameras.", Toast.LENGTH_SHORT);
            return;
        }
        List<String> ids = camera.getAvailableLensIds();
        if (ids.isEmpty()) {
            host.showVideoModeUnsupported("Camera discovery");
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

        host.showVideoOptionPanel("LENS DISCOVERY", choices, details, original, value -> {
            int index = indexOf(choices, value);
            if (index < 0) return;
            String nextId = ids.get(index);
            if (nextId.equals(camera.getCurrentCameraId())) {
                lens = camera.getLensLabel(nextId);
                host.refresh();
                return;
            }
            if (camera.switchCamera(nextId)) {
                lens = camera.getLensLabel(nextId);
                preferences.edit().putString(PREF_CAMERA_ID, nextId).apply();
                host.setVideoModeStatus("SWITCHING CAMERA");
                host.refresh();
            } else if (host.isRestoringOptionPanel()) {
                deferredLensRestoreId = nextId;
            } else {
                host.showVideoModeToast(
                        "Camera switch is unavailable while another switch is active.",
                        Toast.LENGTH_SHORT);
            }
        });
    }

    private boolean cameraReady() {
        if (camera == null || selectedSize == null) {
            host.showVideoModeToast("Camera is still initializing.", Toast.LENGTH_SHORT);
            return false;
        }
        return true;
    }

    private void persistVideoMode() {
        preferences.edit()
                .putString(PREF_VIDEO_SIZE, selectedSize == null
                        ? resolution : CameraController.formatSize(selectedSize))
                .putInt(PREF_FPS, parseFrameRate())
                .apply();
    }

    private boolean contains(int[] values, int target) {
        for (int value : values) if (value == target) return true;
        return false;
    }

    private int indexOf(String[] values, String selected) {
        if (values == null || selected == null) return -1;
        for (int i = 0; i < values.length; i++) {
            if (selected.equals(values[i])) return i;
        }
        return -1;
    }
}
