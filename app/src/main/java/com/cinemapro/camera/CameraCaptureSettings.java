package com.cinemapro.camera;

import android.hardware.camera2.CameraCharacteristics;
import android.hardware.camera2.CaptureRequest;
import android.util.Range;

/** Holds manual sensor choices and applies them to Camera2 capture requests. */
final class CameraCaptureSettings {
    interface Host {
        CameraCharacteristics captureSettingsCharacteristics();
        int captureSettingsFrameRate();
        Range<Integer> captureSettingsFrameRateRange();
        long captureSettingsMaximumFrameDurationNs();
    }

    private final Host host;

    private int exposureCompensation;
    private boolean aeLock;
    private int iso = 400;
    private long exposureNs = 1_000_000_000L / 48;
    private boolean manualIso;
    private boolean manualExposure;
    private int whiteBalanceMode = CaptureRequest.CONTROL_AWB_MODE_AUTO;
    private boolean manualFocus;
    private float focusDistance;
    private int colorEffectMode = CaptureRequest.CONTROL_EFFECT_MODE_OFF;

    CameraCaptureSettings(Host host) {
        this.host = host;
    }

    private CameraCharacteristics characteristics() {
        return host.captureSettingsCharacteristics();
    }

    private boolean supportsManualSensor() {
        CameraCharacteristics characteristics = characteristics();
        if (characteristics == null) return false;
        int[] capabilities = characteristics.get(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES);
        if (capabilities == null) return false;
        for (int capability : capabilities) {
            if (capability == CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES_MANUAL_SENSOR) {
                return true;
            }
        }
        return false;
    }

    boolean supportsManualIso() {
        CameraCharacteristics characteristics = characteristics();
        return supportsManualSensor() && characteristics.get(
                CameraCharacteristics.SENSOR_INFO_SENSITIVITY_RANGE) != null;
    }

    boolean supportsManualExposure() {
        CameraCharacteristics characteristics = characteristics();
        return supportsManualSensor() && characteristics.get(
                CameraCharacteristics.SENSOR_INFO_EXPOSURE_TIME_RANGE) != null;
    }

    Range<Integer> isoRange() {
        CameraCharacteristics characteristics = characteristics();
        return characteristics == null ? null
                : characteristics.get(CameraCharacteristics.SENSOR_INFO_SENSITIVITY_RANGE);
    }

    Range<Long> exposureRange() {
        CameraCharacteristics characteristics = characteristics();
        return characteristics == null ? null
                : characteristics.get(CameraCharacteristics.SENSOR_INFO_EXPOSURE_TIME_RANGE);
    }

    int[] supportedAwbModes() {
        CameraCharacteristics characteristics = characteristics();
        int[] modes = characteristics == null ? null
                : characteristics.get(CameraCharacteristics.CONTROL_AWB_AVAILABLE_MODES);
        return modes == null ? new int[0] : modes;
    }

    int[] supportedEffectModes() {
        CameraCharacteristics characteristics = characteristics();
        int[] modes = characteristics == null ? null
                : characteristics.get(CameraCharacteristics.CONTROL_AVAILABLE_EFFECTS);
        return modes == null ? new int[]{CaptureRequest.CONTROL_EFFECT_MODE_OFF} : modes;
    }

    boolean supportsManualFocus() {
        CameraCharacteristics characteristics = characteristics();
        if (characteristics == null) return false;
        Float distance = characteristics.get(CameraCharacteristics.LENS_INFO_MINIMUM_FOCUS_DISTANCE);
        int[] modes = characteristics.get(CameraCharacteristics.CONTROL_AF_AVAILABLE_MODES);
        return distance != null && distance > 0f && modes != null;
    }

    float minimumFocusDistance() {
        CameraCharacteristics characteristics = characteristics();
        Float distance = characteristics == null ? null
                : characteristics.get(CameraCharacteristics.LENS_INFO_MINIMUM_FOCUS_DISTANCE);
        return distance == null ? 0f : distance;
    }

    boolean isManualFocus() {
        return manualFocus;
    }

    void setManualFocus(boolean enabled, float distanceDiopters) {
        manualFocus = enabled;
        focusDistance = Math.max(0f, Math.min(minimumFocusDistance(), distanceDiopters));
    }

    void setColorEffectMode(int mode) {
        colorEffectMode = mode;
    }

    void setManualIso(boolean enabled, int value) {
        manualIso = enabled;
        iso = value;
    }

    void setManualExposure(boolean enabled, long valueNs) {
        manualExposure = enabled;
        exposureNs = valueNs;
    }

    void setWhiteBalanceMode(int mode) {
        whiteBalanceMode = mode;
    }

    Range<Integer> exposureCompensationRange() {
        CameraCharacteristics characteristics = characteristics();
        return characteristics == null ? null
                : characteristics.get(CameraCharacteristics.CONTROL_AE_COMPENSATION_RANGE);
    }

    float exposureCompensationStep() {
        CameraCharacteristics characteristics = characteristics();
        android.util.Rational step = characteristics == null ? null
                : characteristics.get(CameraCharacteristics.CONTROL_AE_COMPENSATION_STEP);
        return step == null ? 0f : step.floatValue();
    }

    boolean supportsExposureCompensation() {
        Range<Integer> range = exposureCompensationRange();
        return range != null && range.getLower() < range.getUpper()
                && exposureCompensationStep() > 0f;
    }

    boolean supportsAeLock() {
        CameraCharacteristics characteristics = characteristics();
        return characteristics != null && Boolean.TRUE.equals(
                characteristics.get(CameraCharacteristics.CONTROL_AE_LOCK_AVAILABLE));
    }

    void setExposureCompensation(int steps) {
        exposureCompensation = steps;
    }

    void setAeLock(boolean locked) {
        aeLock = locked;
    }

    void applyTo(CaptureRequest.Builder builder) {
        CameraCharacteristics characteristics = characteristics();
        builder.set(CaptureRequest.CONTROL_MODE, CaptureRequest.CONTROL_MODE_AUTO);
        builder.set(CaptureRequest.CONTROL_AWB_MODE, whiteBalanceMode);

        int[] afModes = characteristics == null ? null
                : characteristics.get(CameraCharacteristics.CONTROL_AF_AVAILABLE_MODES);
        if (afModes != null) {
            for (int mode : afModes) {
                if (mode == CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_VIDEO) {
                    builder.set(CaptureRequest.CONTROL_AF_MODE, mode);
                    break;
                }
            }
        }

        boolean manual = manualIso || manualExposure;
        builder.set(CaptureRequest.CONTROL_AE_MODE, manual
                ? CaptureRequest.CONTROL_AE_MODE_OFF : CaptureRequest.CONTROL_AE_MODE_ON);
        if (manual && supportsManualIso()) {
            Range<Integer> range = isoRange();
            builder.set(CaptureRequest.SENSOR_SENSITIVITY, clamp(iso, range));
        }
        if (manual && supportsManualExposure()) {
            Range<Long> range = exposureRange();
            long selectedExposure = clamp(exposureNs, range);
            builder.set(CaptureRequest.SENSOR_EXPOSURE_TIME, selectedExposure);
            long frameDuration = Math.max(
                    1_000_000_000L / Math.max(1, host.captureSettingsFrameRate()),
                    selectedExposure);
            long maximumFrameDurationNs = host.captureSettingsMaximumFrameDurationNs();
            if (maximumFrameDurationNs > 0L) {
                frameDuration = Math.min(frameDuration, maximumFrameDurationNs);
            }
            builder.set(CaptureRequest.SENSOR_FRAME_DURATION, frameDuration);
        }
        if (!manual && supportsExposureCompensation()) {
            builder.set(CaptureRequest.CONTROL_AE_EXPOSURE_COMPENSATION,
                    clamp(exposureCompensation, exposureCompensationRange()));
        }
        if (supportsAeLock()) {
            builder.set(CaptureRequest.CONTROL_AE_LOCK, !manual && aeLock);
        }
        builder.set(CaptureRequest.CONTROL_EFFECT_MODE, colorEffectMode);
        if (manualFocus && supportsManualFocus()) {
            builder.set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_OFF);
            builder.set(CaptureRequest.LENS_FOCUS_DISTANCE, focusDistance);
        }
        Range<Integer> frameRateRange = host.captureSettingsFrameRateRange();
        if (frameRateRange != null) {
            builder.set(CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE, frameRateRange);
        }
    }

    private static int clamp(int value, Range<Integer> range) {
        return Math.max(range.getLower(), Math.min(range.getUpper(), value));
    }

    private static long clamp(long value, Range<Long> range) {
        return Math.max(range.getLower(), Math.min(range.getUpper(), value));
    }
}
