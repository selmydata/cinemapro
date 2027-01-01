package com.cinemapro.camera;

import android.util.Range;
import android.util.Size;

import java.util.List;

/** Validates and applies video resolution/frame-rate changes without losing the prior mode. */
final class CameraVideoModeController {
    private final CameraEngineState state;
    private final CameraVideoCapabilities capabilities;
    private final CameraPreviewSessionController preview;
    private final CameraStillCaptureController stillCapture;
    private final CameraRecordingController recording;
    private final CameraCaptureRequestController requests;

    CameraVideoModeController(CameraEngineState state, CameraVideoCapabilities capabilities,
            CameraPreviewSessionController preview, CameraStillCaptureController stillCapture,
            CameraRecordingController recording, CameraCaptureRequestController requests) {
        this.state = state;
        this.capabilities = capabilities;
        this.preview = preview;
        this.stillCapture = stillCapture;
        this.recording = recording;
        this.requests = requests;
    }

    List<Size> getSupportedVideoSizes() {
        return capabilities.getSupportedVideoSizes(state.characteristics, state.streamMap);
    }

    Size getDefaultVideoSize() {
        return capabilities.getDefaultVideoSize(state.characteristics, state.streamMap);
    }

    Size findVideoSize(String value) {
        return capabilities.findVideoSize(state.characteristics, state.streamMap, value);
    }

    List<Integer> getSupportedFrameRates(Size size) {
        return capabilities.getSupportedFrameRates(state.characteristics, state.streamMap, size);
    }

    int getMaxFrameRate(Size size) {
        return capabilities.getMaxFrameRate(state.characteristics, state.streamMap, size);
    }

    Range<Integer> findFrameRateRange(Size size, int fps) {
        return capabilities.findFrameRateRange(state.characteristics, state.streamMap, size, fps);
    }

    int recommendedVideoBitRate(Size size, int fps) {
        return capabilities.recommendedVideoBitRate(size, fps);
    }

    boolean isModeSupported(Size size, int fps) {
        return size != null && getSupportedVideoSizes().contains(size)
                && getSupportedFrameRates(size).contains(fps);
    }

    boolean setVideoMode(Size size, int fps) {
        if (!isModeSupported(size, fps)) return false;
        Range<Integer> range = findFrameRateRange(size, fps);
        if (range == null) return false;

        Size previousSize = state.selectedSize;
        int previousFps = state.selectedFps;
        Range<Integer> previousRange = state.selectedFpsRange;
        boolean sizeChanged = previousSize == null || !previousSize.equals(size);

        state.selectedSize = size;
        state.selectedFps = fps;
        state.selectedFpsRange = range;

        if (sizeChanged) {
            boolean restartPreview = state.device != null && state.session != null
                    && !recording.isRecording();
            if (restartPreview) {
                try { state.session.stopRepeating(); } catch (Exception ignored) { }
                state.session.close();
                state.session = null;
                state.request = null;
            }

            if (!preview.configurePreviewBufferSize(size)) {
                state.selectedSize = previousSize;
                state.selectedFps = previousFps;
                state.selectedFpsRange = previousRange;
                if (previousSize != null) preview.configurePreviewBufferSize(previousSize);
                if (restartPreview) preview.startPreview();
                return false;
            }

            stillCapture.recreateImageReader(size);
            if (restartPreview) preview.startPreview();
        }

        requests.applyCurrentRequest();
        return true;
    }
}
