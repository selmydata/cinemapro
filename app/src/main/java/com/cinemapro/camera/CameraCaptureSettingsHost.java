package com.cinemapro.camera;

import android.hardware.camera2.CameraCharacteristics;
import android.util.Range;

/** Supplies active camera timing and characteristics to manual capture settings. */
final class CameraCaptureSettingsHost implements CameraCaptureSettings.Host {
    private final CameraEngineState state;

    CameraCaptureSettingsHost(CameraEngineState state) {
        this.state = state;
    }

    @Override public CameraCharacteristics captureSettingsCharacteristics() {
        return state.characteristics;
    }

    @Override public int captureSettingsFrameRate() {
        return state.selectedFps;
    }

    @Override public Range<Integer> captureSettingsFrameRateRange() {
        return state.selectedFpsRange;
    }

    @Override public long captureSettingsMaximumFrameDurationNs() {
        return state.maxFrameDurationNs;
    }
}
