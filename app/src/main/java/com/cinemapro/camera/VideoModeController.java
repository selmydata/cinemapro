package com.cinemapro.camera;

import android.app.Activity;
import android.content.SharedPreferences;
import android.util.Size;
import android.view.Gravity;
import android.view.SurfaceView;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.Toast;

import java.util.List;
import java.util.Locale;
import java.util.TreeSet;
import java.util.function.Consumer;

/**
 * Owns video-mode selection, persistence, and preview framing.
 *
 * This controller delegates camera operations to CameraController without changing
 * the Camera2 configuration path. Activity-specific UI updates are routed through Host.
 */
final class VideoModeController {
    interface Host {
        CameraController getVideoModeCamera();
        boolean isVideoModeCameraReady();
        Size getVideoModeSelectedSize();
        void setVideoModeSelectedSize(Size size);
        String getVideoModeResolution();
        void setVideoModeResolution(String value);
        String getVideoModeFrameRate();
        void setVideoModeFrameRate(String value);
        String getVideoModeAspectRatio();
        void setVideoModeAspectRatio(String value);
        void setVideoModeStatus(String value);
        void refreshVideoModeControls();
        void showVideoModeOptionPanel(String title, String[] choices, String[] details,
                String original, Consumer<String> result);
        void showUnsupportedVideoModeFeature(String feature);
        void adaptExposureForVideoMode();
    }

    private static final String PREF_VIDEO_SIZE = "video_size";
    private static final String PREF_FPS = "video_fps";
    private static final String PREF_ASPECT_RATIO = "aspect_ratio";

    private final Activity activity;
    private final Host host;
    private final SharedPreferences preferences;
    private final SurfaceView preview;

    VideoModeController(Activity activity, Host host, SharedPreferences preferences,
            SurfaceView preview) {
        this.activity = activity;
        this.host = host;
        this.preferences = preferences;
        this.preview = preview;
    }

    void configureInitialVideoMode() {
        CameraController camera = host.getVideoModeCamera();
        if (camera == null) return;
        List<Size> sizes = camera.getSupportedVideoSizes();
        if (sizes.isEmpty()) {
            host.setVideoModeResolution("N/A");
            host.setVideoModeFrameRate("N/A");
            host.setVideoModeStatus("NO VIDEO OUTPUT");
            host.refreshVideoModeControls();
            Toast.makeText(activity, "Camera2 did not advertise a MediaRecorder output size.",
                    Toast.LENGTH_LONG).show();
            return;
        }

        // A saved user selection wins only if this camera still advertises it.
        String savedSize = preferences.getString(PREF_VIDEO_SIZE, null);
        Size candidate = camera.findVideoSize(savedSize);
        if (candidate == null) candidate = camera.getDefaultVideoSize();
        host.setVideoModeSelectedSize(candidate);

        List<Integer> supportedRates = camera.getSupportedFrameRates(candidate);
        int savedFps = preferences.getInt(PREF_FPS, -1);
        int chosenFps = supportedRates.contains(savedFps)
                ? savedFps : camera.getMaxFrameRate(candidate);

        if (chosenFps <= 0 || !camera.setVideoMode(candidate, chosenFps)) {
            host.setVideoModeStatus("UNSUPPORTED VIDEO MODE");
            Toast.makeText(activity, "No compatible Camera2 video frame-rate mode was found.",
                    Toast.LENGTH_LONG).show();
            return;
        }

        host.setVideoModeResolution(CameraController.formatResolutionLabel(candidate));
        host.setVideoModeFrameRate(String.valueOf(chosenFps));
        persistVideoMode();
        host.refreshVideoModeControls();
    }

    void chooseResolution() {
        if (!host.isVideoModeCameraReady()) return;
        CameraController camera = host.getVideoModeCamera();
        if (camera == null) return;
        if (camera.isRecording()) {
            Toast.makeText(activity, "Stop recording before changing resolution.", Toast.LENGTH_SHORT).show();
            return;
        }
        List<Size> sizes = camera.getSupportedVideoSizes();
        if (sizes.isEmpty()) {
            host.showUnsupportedVideoModeFeature("Video resolutions");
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
        final Size originalSize = host.getVideoModeSelectedSize();
        final int originalFps = parseFps();
        String original = CameraController.formatResolutionLabel(originalSize) + "  ·  "
                + CameraController.formatSize(originalSize);
        host.showVideoModeOptionPanel("RESOLUTION", choices, details, original, value -> {
            int index = indexOf(choices, value);
            if (index < 0) return;
            Size nextSize = sizes.get(index);
            CameraController activeCamera = host.getVideoModeCamera();
            if (activeCamera == null) return;
            List<Integer> rates = activeCamera.getSupportedFrameRates(nextSize);
            int preferredFps = value.equals(original) ? originalFps : parseFps();
            int nextFps = rates.contains(preferredFps)
                    ? preferredFps : activeCamera.getMaxFrameRate(nextSize);
            if (nextFps <= 0 || !activeCamera.setVideoMode(nextSize, nextFps)) {
                Toast.makeText(activity, "That resolution has no usable frame-rate mode.",
                        Toast.LENGTH_LONG).show();
                return;
            }
            host.setVideoModeSelectedSize(nextSize);
            host.setVideoModeResolution(CameraController.formatResolutionLabel(nextSize));
            host.setVideoModeFrameRate(String.valueOf(nextFps));
            persistVideoMode();
            host.refreshVideoModeControls();
            adjustPreviewBounds();
            host.adaptExposureForVideoMode();
        });
    }

    void chooseFrameRate() {
        if (!host.isVideoModeCameraReady() || host.getVideoModeSelectedSize() == null) return;
        CameraController camera = host.getVideoModeCamera();
        if (camera == null) return;
        if (camera.isRecording()) {
            Toast.makeText(activity, "Stop recording before changing frame rate.", Toast.LENGTH_SHORT).show();
            return;
        }
        Size selectedSize = host.getVideoModeSelectedSize();
        List<Integer> rates = camera.getSupportedFrameRates(selectedSize);
        if (rates.isEmpty()) {
            Toast.makeText(activity, "No frame rates are reported for this video size.",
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
        host.showVideoModeOptionPanel("FRAME RATE", choices, details, original, value -> {
            int index = indexOf(choices, value);
            if (index < 0) return;
            int nextFps = rates.get(index);
            CameraController activeCamera = host.getVideoModeCamera();
            if (activeCamera != null && activeCamera.setVideoMode(
                    host.getVideoModeSelectedSize(), nextFps)) {
                host.setVideoModeFrameRate(String.valueOf(nextFps));
                persistVideoMode();
                host.refreshVideoModeControls();
                host.adaptExposureForVideoMode();
            } else {
                Toast.makeText(activity, "Camera2 rejected that frame-rate mode.",
                        Toast.LENGTH_LONG).show();
            }
        });
    }

    void adjustPreviewBounds() {
        Size selectedSize = host.getVideoModeSelectedSize();
        if (selectedSize == null || preview == null) return;
        FrameLayout container = activity.findViewById(R.id.viewfinder_container);
        if (container == null) return;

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
        String aspectRatio = host.getVideoModeAspectRatio();
        CameraController camera = host.getVideoModeCamera();
        if ("4:3 (Full Sensor)".equals(aspectRatio) && camera != null) {
            double sensorRatio = camera.getSensorAspectRatio();
            if (sensorRatio > 0d) return sensorRatio;
        }
        String[] parts = aspectRatio.split(":");
        try {
            return Double.parseDouble(parts[0]) / Double.parseDouble(parts[1]);
        } catch (Exception ignored) {
            Size selectedSize = host.getVideoModeSelectedSize();
            return selectedSize == null ? 16d / 9d
                    : (double) selectedSize.getWidth() / selectedSize.getHeight();
        }
    }

    private void updateAspectFraming(int previewWidth, int previewHeight) {
        View guides = activity.findViewById(R.id.frame_lines);
        View top = activity.findViewById(R.id.aspect_mask_top);
        View bottom = activity.findViewById(R.id.aspect_mask_bottom);
        View left = activity.findViewById(R.id.aspect_mask_left);
        View right = activity.findViewById(R.id.aspect_mask_right);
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

    void chooseAspectRatio() {
        String[] options = new String[]{
                "16:9", "21:9", "1.59:1", "65:24", "4:3", "4:3 (Full Sensor)"
        };
        String sensorDetail;
        CameraController camera = host.getVideoModeCamera();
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
        host.showVideoModeOptionPanel("ASPECT RATIO", options, details,
                host.getVideoModeAspectRatio(), value -> {
            host.setVideoModeAspectRatio(value);
            preferences.edit().putString(PREF_ASPECT_RATIO, value).apply();
            host.refreshVideoModeControls();
            adjustPreviewBounds();
        });
    }

    int parseFps() {
        try {
            return Integer.parseInt(host.getVideoModeFrameRate());
        } catch (Exception ignored) {
            return -1;
        }
    }

    private void persistVideoMode() {
        Size selectedSize = host.getVideoModeSelectedSize();
        preferences.edit()
                .putString(PREF_VIDEO_SIZE, selectedSize == null
                        ? host.getVideoModeResolution() : CameraController.formatSize(selectedSize))
                .putInt(PREF_FPS, parseFps())
                .apply();
    }

    private int indexOf(String[] values, String selected) {
        if (values == null || selected == null) return -1;
        for (int i = 0; i < values.length; i++) {
            if (selected.equals(values[i])) return i;
        }
        return -1;
    }
}
