package com.cinemapro.camera;

import android.app.Activity;
import android.content.SharedPreferences;
import android.hardware.camera2.CaptureRequest;
import android.util.Range;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeSet;
import java.util.LinkedHashMap;
import java.util.function.Consumer;

/**
 * Owns manual exposure, focus, and white-balance selections and their
 * Camera2 state transitions. CameraController remains the Camera2 engine.
 */
final class ExposureControlController {
    interface Host {
        Activity activity();
        CameraController camera();
        SharedPreferences preferences();
        boolean cameraReady();
        boolean recording();
        int frameRate();
        void showExposureOptions(String title, String[] choices, String[] details,
                String original, Consumer<String> result);
        void refresh();
        void setExposureStatus(String value);
        void showNotSupported(String control);
        void unsupported(String feature);
    }

    private static final String PREF_FOCUS = "focus_mode";

    private final Host host;

    private String iso = "AUTO";
    private String shutter = "AUTO";
    private String whiteBalance = "AUTO";
    private String focus = "AF";
    private int exposureCompensationSteps;
    private String exposureCompensationLabel = "0 EV";
    private boolean aeLocked;

    ExposureControlController(Host host) {
        this.host = host;
    }

    String iso() {
        return iso;
    }

    String shutter() {
        return shutter;
    }

    String whiteBalance() {
        return whiteBalance;
    }

    String focus() {
        return focus;
    }

    String exposureCompensationLabel() {
        return exposureCompensationLabel;
    }

    String aeLockLabel() {
        return aeLocked ? "ON" : "OFF";
    }

    void restoreExposureSelection(String restoredIso, String restoredShutter) {
        iso = restoredIso;
        shutter = restoredShutter;
        applyExposureControls();
    }

    private boolean canAdjustAutoExposure(String control, boolean supported) {
        if (!host.cameraReady()) return false;
        if (!supported) {
            host.showNotSupported(control);
            return false;
        }
        if (host.recording()) {
            Toast.makeText(host.activity(), R.string.stop_recording_first, Toast.LENGTH_SHORT).show();
            return false;
        }
        if (!"AUTO".equals(iso)) {
            Toast.makeText(host.activity(), R.string.auto_exposure_first, Toast.LENGTH_SHORT).show();
            return false;
        }
        return true;
    }

    void chooseExposureCompensation() {
        CameraController camera = host.camera();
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
        Map<String, Integer> options = new LinkedHashMap<>();
        for (int value : steps) options.put(formatEv(value * step), value);
        host.showExposureOptions("EXPOSURE", options.keySet().toArray(new String[0]), null,
                exposureCompensationLabel, value -> {
                    Integer chosen = options.get(value);
                    if (chosen == null) return;
                    exposureCompensationSteps = chosen;
                    exposureCompensationLabel = value;
                    CameraController activeCamera = host.camera();
                    if (activeCamera != null) {
                        activeCamera.setExposureCompensation(exposureCompensationSteps);
                    }
                    host.refresh();
                });
    }

    private String formatEv(float value) {
        return value == 0f ? "0 EV" : String.format(Locale.US, "%+.1f EV", value);
    }

    void chooseAeLock() {
        CameraController camera = host.camera();
        if (!canAdjustAutoExposure("AE lock", camera != null && camera.supportsAeLock())) return;
        host.showExposureOptions("AE LOCK", new String[]{"OFF", "ON"}, null,
                aeLockLabel(), value -> {
                    aeLocked = "ON".equals(value);
                    CameraController activeCamera = host.camera();
                    if (activeCamera != null) activeCamera.setAeLock(aeLocked);
                    host.refresh();
                });
    }

    void chooseIso() {
        if (!host.cameraReady()) return;
        CameraController camera = host.camera();
        if (camera == null) return;
        if (!camera.supportsManualIso() || !camera.supportsManualExposure()) {
            host.showNotSupported("ISO");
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

        host.showExposureOptions("ISO", options.toArray(new String[0]),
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
                            Toast.makeText(host.activity(),
                                    "This frame rate leaves no supported manual shutter time.",
                                    Toast.LENGTH_LONG).show();
                        }
                    }
                    applyExposureControls();
                    host.refresh();
                });
    }

    void chooseShutter() {
        if (!host.cameraReady()) return;
        CameraController camera = host.camera();
        if (camera == null) return;
        if (!camera.supportsManualIso() || !camera.supportsManualExposure()) {
            host.showNotSupported("Shutter speed");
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
                long framePeriodNs = 1_000_000_000L / Math.max(1, host.frameRate());
                if (exposureNs >= range.getLower() && exposureNs <= range.getUpper()
                        && exposureNs <= framePeriodNs) {
                    options.add("1/" + denominator);
                    details.add("Manual exposure · frame period "
                            + String.valueOf(host.frameRate()) + " FPS");
                }
            }
        }

        host.showExposureOptions("SHUTTER SPEED", options.toArray(new String[0]),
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
                            Toast.makeText(host.activity(),
                                    "Manual ISO is unavailable on this camera.",
                                    Toast.LENGTH_LONG).show();
                        }
                    }
                    applyExposureControls();
                    host.refresh();
                });
    }

    void chooseFocus() {
        if (!host.cameraReady()) return;
        CameraController camera = host.camera();
        if (camera == null) return;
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

        host.showExposureOptions("FOCUS", options.toArray(new String[0]), details.toArray(new String[0]),
                focus, value -> {
                    focus = value;
                    CameraController activeCamera = host.camera();
                    if (activeCamera == null) return;
                    if ("AF".equals(value)) {
                        activeCamera.setManualFocus(false, 0f);
                    } else if ("INFINITY".equals(value)) {
                        activeCamera.setManualFocus(true, 0f);
                    } else if ("NEAR".equals(value)) {
                        activeCamera.setManualFocus(true, minimumDistance);
                    } else {
                        float meters = Float.parseFloat(value.substring(0, value.length() - 1));
                        activeCamera.setManualFocus(true, 1f / meters);
                    }
                    host.preferences().edit().putString(PREF_FOCUS, focus).apply();
                    host.refresh();
                });
    }

    void applyFocusControl() {
        CameraController camera = host.camera();
        if (camera == null) return;
        SharedPreferences preferences = host.preferences();
        String saved = preferences.getString(PREF_FOCUS, "AF");
        if ("AF".equals(saved) || !camera.supportsManualFocus()) {
            focus = "AF";
            camera.setManualFocus(false, 0f);
            preferences.edit().putString(PREF_FOCUS, "AF").apply();
            host.refresh();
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
        host.refresh();
    }

    void chooseWhiteBalance() {
        if (!host.cameraReady()) return;
        CameraController camera = host.camera();
        if (camera == null) return;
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
        host.showExposureOptions("WHITE BALANCE", choices.toArray(new String[0]),
                details.toArray(new String[0]), whiteBalance, value -> {
                    whiteBalance = value;
                    applyWhiteBalance();
                    host.refresh();
                });
    }

    private boolean contains(int[] values, int target) {
        for (int value : values) if (value == target) return true;
        return false;
    }

    void adaptManualShutterForFrameRate() {
        CameraController camera = host.camera();
        if (camera == null || "AUTO".equals(shutter)) return;
        try {
            int denominator = Integer.parseInt(shutter.substring(shutter.indexOf('/') + 1));
            long exposureNs = 1_000_000_000L / denominator;
            long framePeriodNs = 1_000_000_000L / Math.max(1, host.frameRate());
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
                host.refresh();
                Toast.makeText(host.activity(),
                        "Shutter adjusted to preserve the selected frame rate.",
                        Toast.LENGTH_SHORT).show();
            }
        } catch (Exception ignored) { }
    }

    private String defaultManualShutter() {
        CameraController camera = host.camera();
        if (camera == null || !camera.supportsManualExposure()) return null;
        Range<Long> range = camera.exposureRange();
        long framePeriod = 1_000_000_000L / Math.max(1, host.frameRate());
        if (framePeriod < range.getLower()) return null;
        long exposure = Math.max(range.getLower(), Math.min(range.getUpper(), framePeriod / 2L));
        exposure = Math.min(exposure, framePeriod);
        if (exposure <= 0L) return null;
        long denominator = Math.max(1L, Math.round(1_000_000_000d / exposure));
        return "1/" + denominator;
    }

    private String defaultManualIso() {
        CameraController camera = host.camera();
        if (camera == null || !camera.supportsManualIso()) return null;
        Range<Integer> range = camera.isoRange();
        return String.valueOf(Math.max(range.getLower(), Math.min(range.getUpper(), 400)));
    }

    void applyExposureControls() {
        CameraController camera = host.camera();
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
            camera.setManualExposure(false,
                    1_000_000_000L / Math.max(1, host.frameRate()));
            host.setExposureStatus("AUTO EXPOSURE");
            host.refresh();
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
            host.unsupported("Manual exposure");
            return;
        }
        Range<Integer> isoLimits = camera.isoRange();
        Range<Long> exposureLimits = camera.exposureRange();
        if (isoValue < isoLimits.getLower() || isoValue > isoLimits.getUpper()
                || exposureValue < exposureLimits.getLower() || exposureValue > exposureLimits.getUpper()) {
            host.unsupported("Selected exposure");
            return;
        }
        camera.setManualIso(true, isoValue);
        camera.setManualExposure(true, exposureValue);
        host.setExposureStatus("MANUAL EXPOSURE");
    }

    void applyWhiteBalance() {
        CameraController camera = host.camera();
        if (camera == null) return;
        int mode;
        switch (whiteBalance) {
            case "DAYLIGHT": mode = CaptureRequest.CONTROL_AWB_MODE_DAYLIGHT; break;
            case "CLOUDY": mode = CaptureRequest.CONTROL_AWB_MODE_CLOUDY_DAYLIGHT; break;
            case "TUNGSTEN": mode = CaptureRequest.CONTROL_AWB_MODE_INCANDESCENT; break;
            case "FLUORESCENT": mode = CaptureRequest.CONTROL_AWB_MODE_FLUORESCENT; break;
            default: mode = CaptureRequest.CONTROL_AWB_MODE_AUTO;
        }
        if (contains(camera.supportedAwbModes(), mode)) {
            camera.setWhiteBalanceMode(mode);
        } else {
            whiteBalance = "AUTO";
            camera.setWhiteBalanceMode(CaptureRequest.CONTROL_AWB_MODE_AUTO);
        }
    }

    void applyExposureCompensation() {
        CameraController camera = host.camera();
        if (camera != null) camera.setExposureCompensation(exposureCompensationSteps);
    }

    void applyAeLock() {
        CameraController camera = host.camera();
        if (camera != null) camera.setAeLock(aeLocked);
    }
}
