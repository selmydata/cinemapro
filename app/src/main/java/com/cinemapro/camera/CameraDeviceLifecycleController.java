package com.cinemapro.camera;

import android.content.Context;
import android.hardware.camera2.CameraAccessException;
import android.hardware.camera2.CameraCharacteristics;
import android.hardware.camera2.CameraCaptureSession;
import android.hardware.camera2.CameraDevice;
import android.hardware.camera2.CameraManager;
import android.hardware.camera2.CaptureRequest;
import android.hardware.camera2.params.StreamConfigurationMap;
import android.media.MediaRecorder;
import android.util.Range;
import android.util.Size;

import java.util.List;

/** Coordinates camera-device opening, optical switching, and rollback to a known-good lens. */
final class CameraDeviceLifecycleController {
    interface Host {
        Context deviceContext();
        CameraManager deviceManager();
        CameraLensCatalog lensCatalog();
        CameraVideoCapabilities videoCapabilityProvider();

        String cameraId();
        void setCameraId(String id);
        CameraCharacteristics characteristics();
        void setCharacteristics(CameraCharacteristics value);
        StreamConfigurationMap streamMap();
        void setStreamMap(StreamConfigurationMap value);
        Size selectedSize();
        void setSelectedSize(Size value);
        int selectedFrameRate();
        void setSelectedFrameRate(int value);
        Range<Integer> selectedFrameRateRange();
        void setSelectedFrameRateRange(Range<Integer> value);
        long maximumFrameDurationNs();
        void setMaximumFrameDurationNs(long value);

        CameraDevice device();
        void setDevice(CameraDevice value);
        CameraCaptureSession session();
        void setSession(CameraCaptureSession value);
        void clearCaptureRequest();

        boolean isClosing();
        boolean isRecording();
        boolean configurePreviewBufferSize(Size videoSize);
        void startPreview();
        void startStillCaptureWorker();
        void createStillImageReader(Size size);
        void recreateStillImageReader(Size size);
        void notifyDeviceError(String message);
    }

    private static final class CameraState {
        final String cameraId;
        final CameraCharacteristics characteristics;
        final StreamConfigurationMap streamMap;
        final Size selectedSize;
        final int selectedFps;
        final Range<Integer> selectedFpsRange;
        final long maxFrameDurationNs;

        CameraState(String cameraId, CameraCharacteristics characteristics,
                StreamConfigurationMap streamMap, Size selectedSize, int selectedFps,
                Range<Integer> selectedFpsRange, long maxFrameDurationNs) {
            this.cameraId = cameraId;
            this.characteristics = characteristics;
            this.streamMap = streamMap;
            this.selectedSize = selectedSize;
            this.selectedFps = selectedFps;
            this.selectedFpsRange = selectedFpsRange;
            this.maxFrameDurationNs = maxFrameDurationNs;
        }
    }

    private final Host host;
    private boolean switchingCamera;
    private CameraState rollbackCameraState;

    CameraDeviceLifecycleController(Host host) {
        this.host = host;
    }

    boolean isSwitchingCamera() {
        return switchingCamera;
    }

    void onSwitchReady() {
        switchingCamera = false;
        rollbackCameraState = null;
    }

    void cancel() {
        switchingCamera = false;
        rollbackCameraState = null;
    }

    void open(String preferredCameraId) {
        try {
            List<String> availableIds = host.lensCatalog().getAvailableLensIds();
            String selectedCameraId = preferredCameraId != null
                    && availableIds.contains(preferredCameraId)
                    ? preferredCameraId : host.lensCatalog().findBackCamera();
            CameraCharacteristics characteristics =
                    host.deviceManager().getCameraCharacteristics(selectedCameraId);
            StreamConfigurationMap streamMap =
                    characteristics.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP);
            Long maxDuration = characteristics.get(CameraCharacteristics.SENSOR_INFO_MAX_FRAME_DURATION);

            host.setCameraId(selectedCameraId);
            host.setCharacteristics(characteristics);
            host.setStreamMap(streamMap);
            host.setMaximumFrameDurationNs(maxDuration == null ? 0L : maxDuration);
            host.startStillCaptureWorker();

            Size selectedSize = host.videoCapabilityProvider()
                    .getDefaultVideoSize(characteristics, streamMap);
            if (selectedSize == null) {
                host.notifyDeviceError(host.deviceContext().getString(R.string.no_camera_video_sizes));
                return;
            }
            host.setSelectedSize(selectedSize);
            if (!host.configurePreviewBufferSize(selectedSize)) {
                host.notifyDeviceError(
                        host.deviceContext().getString(R.string.camera_preview_1080p_unavailable));
                return;
            }
            host.createStillImageReader(selectedSize);

            int selectedFps = host.videoCapabilityProvider()
                    .getMaxFrameRate(characteristics, streamMap, selectedSize);
            Range<Integer> selectedRange = host.videoCapabilityProvider()
                    .findFrameRateRange(characteristics, streamMap, selectedSize, selectedFps);
            host.setSelectedFrameRate(selectedFps);
            host.setSelectedFrameRateRange(selectedRange);
            openSelectedDevice();
        } catch (Exception e) {
            host.notifyDeviceError(host.deviceContext().getString(
                    R.string.camera_unavailable_format, e.getMessage()));
        }
    }

    private void openSelectedDevice() throws CameraAccessException {
        final String requestId = host.cameraId();
        host.deviceManager().openCamera(requestId, new CameraDevice.StateCallback() {
            @Override public void onOpened(CameraDevice camera) {
                if (host.isClosing() || !requestId.equals(host.cameraId())) {
                    camera.close();
                    return;
                }
                host.setDevice(camera);
                host.startPreview();
            }

            @Override public void onDisconnected(CameraDevice camera) {
                camera.close();
                if (host.device() == camera) host.setDevice(null);
                if (requestId.equals(host.cameraId())) {
                    handleCameraOpenFailure(host.deviceContext().getString(R.string.camera_disconnected));
                }
            }

            @Override public void onError(CameraDevice camera, int error) {
                camera.close();
                if (host.device() == camera) host.setDevice(null);
                if (requestId.equals(host.cameraId())) {
                    handleCameraOpenFailure(host.deviceContext().getString(
                            R.string.camera2_error_format, error));
                }
            }
        }, null);
    }

    boolean switchCamera(String nextCameraId) {
        if (nextCameraId == null || nextCameraId.equals(host.cameraId())) return true;
        if (host.isRecording() || host.isClosing() || switchingCamera) return false;
        if (!host.lensCatalog().getAvailableLensIds().contains(nextCameraId)) return false;

        CameraState previous = snapshotCameraState();
        try {
            CameraCharacteristics nextCharacteristics =
                    host.deviceManager().getCameraCharacteristics(nextCameraId);
            StreamConfigurationMap nextMap =
                    nextCharacteristics.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP);
            if (nextMap == null || nextMap.getOutputSizes(MediaRecorder.class) == null) {
                host.notifyDeviceError(host.deviceContext().getString(R.string.selected_camera_no_video));
                return false;
            }

            // Validate the candidate while the current camera remains open.
            host.setCharacteristics(nextCharacteristics);
            host.setStreamMap(nextMap);
            Long duration = nextCharacteristics.get(CameraCharacteristics.SENSOR_INFO_MAX_FRAME_DURATION);
            host.setMaximumFrameDurationNs(duration == null ? 0L : duration);

            Size nextSize = host.videoCapabilityProvider().findVideoSize(nextCharacteristics, nextMap,
                    previous.selectedSize == null ? null : CameraController.formatSize(previous.selectedSize));
            if (nextSize == null) {
                nextSize = host.videoCapabilityProvider().getDefaultVideoSize(nextCharacteristics, nextMap);
            }
            if (nextSize == null) {
                restoreCameraState(previous);
                host.notifyDeviceError(
                        host.deviceContext().getString(R.string.selected_camera_no_video_modes));
                return false;
            }

            List<Integer> rates = host.videoCapabilityProvider()
                    .getSupportedFrameRates(nextCharacteristics, nextMap, nextSize);
            int nextFps = rates.contains(previous.selectedFps)
                    ? previous.selectedFps
                    : host.videoCapabilityProvider().getMaxFrameRate(nextCharacteristics, nextMap, nextSize);
            Range<Integer> nextRange = host.videoCapabilityProvider()
                    .findFrameRateRange(nextCharacteristics, nextMap, nextSize, nextFps);
            if (nextFps <= 0 || nextRange == null) {
                restoreCameraState(previous);
                host.notifyDeviceError(host.deviceContext().getString(R.string.selected_camera_no_fps));
                return false;
            }

            switchingCamera = true;
            rollbackCameraState = previous;
            CameraCaptureSession previousSession = host.session();
            if (previousSession != null) {
                try { previousSession.stopRepeating(); } catch (Exception ignored) { }
                previousSession.close();
                host.setSession(null);
            }
            host.clearCaptureRequest();
            CameraDevice previousDevice = host.device();
            if (previousDevice != null) {
                host.setDevice(null);
                previousDevice.close();
            }

            host.setCameraId(nextCameraId);
            host.setCharacteristics(nextCharacteristics);
            host.setStreamMap(nextMap);
            host.setMaximumFrameDurationNs(duration == null ? 0L : duration);
            host.setSelectedSize(nextSize);
            host.setSelectedFrameRate(nextFps);
            host.setSelectedFrameRateRange(nextRange);
            if (!host.configurePreviewBufferSize(nextSize)) {
                throw new IllegalStateException(
                        host.deviceContext().getString(R.string.camera_preview_1080p_unavailable));
            }
            host.recreateStillImageReader(nextSize);
            openSelectedDevice();
            return true;
        } catch (Exception e) {
            String message = host.deviceContext().getString(
                    R.string.camera_switch_failed_format, e.getMessage());
            if (switchingCamera) {
                restoreFailedCameraSwitch(previous, message);
            } else {
                restoreCameraState(previous);
                host.notifyDeviceError(message);
            }
            return false;
        }
    }

    private CameraState snapshotCameraState() {
        return new CameraState(host.cameraId(), host.characteristics(), host.streamMap(),
                host.selectedSize(), host.selectedFrameRate(), host.selectedFrameRateRange(),
                host.maximumFrameDurationNs());
    }

    private void restoreCameraState(CameraState state) {
        host.setCameraId(state.cameraId);
        host.setCharacteristics(state.characteristics);
        host.setStreamMap(state.streamMap);
        host.setSelectedSize(state.selectedSize);
        host.setSelectedFrameRate(state.selectedFps);
        host.setSelectedFrameRateRange(state.selectedFpsRange);
        host.setMaximumFrameDurationNs(state.maxFrameDurationNs);
    }

    private void restoreFailedCameraSwitch(CameraState previous, String message) {
        switchingCamera = false;
        rollbackCameraState = null;
        restoreCameraState(previous);
        if (!host.configurePreviewBufferSize(host.selectedSize())) {
            host.notifyDeviceError(message + " " + host.deviceContext().getString(
                    R.string.camera_preview_1080p_unavailable));
            return;
        }
        host.recreateStillImageReader(host.selectedSize());
        try {
            if (host.device() == null && !host.isClosing()) openSelectedDevice();
        } catch (Exception reopenError) {
            host.notifyDeviceError(message + " " + host.deviceContext().getString(
                    R.string.camera_previous_reopen_failed_format, reopenError.getMessage()));
            return;
        }
        host.notifyDeviceError(message + " " + host.deviceContext().getString(R.string.camera_switch_reverted));
    }

    void handleCameraOpenFailure(String message) {
        if (switchingCamera && rollbackCameraState != null) {
            CameraState previous = rollbackCameraState;
            restoreFailedCameraSwitch(previous, message);
        } else {
            host.notifyDeviceError(message);
        }
    }
}
