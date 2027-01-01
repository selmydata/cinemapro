package com.cinemapro.camera;

import android.Manifest;
import android.content.ContentValues;
import android.content.Context;
import android.content.pm.PackageManager;
import android.graphics.ImageFormat;
import android.graphics.Rect;
import android.hardware.camera2.CameraAccessException;
import android.hardware.camera2.CameraCaptureSession;
import android.hardware.camera2.CameraCharacteristics;
import android.hardware.camera2.CameraDevice;
import android.hardware.camera2.CameraManager;
import android.hardware.camera2.CaptureRequest;
import android.hardware.camera2.params.StreamConfigurationMap;
import android.media.Image;
import android.media.ImageReader;
import android.media.MediaCodecInfo;
import android.media.MediaCodecList;
import android.media.MediaFormat;
import android.media.MediaRecorder;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.ParcelFileDescriptor;
import android.provider.MediaStore;
import android.util.Range;
import android.util.Size;
import android.view.Surface;
import android.view.SurfaceHolder;
import android.view.WindowManager;

import java.io.File;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.TreeSet;

/** Camera2 preview, capability discovery, and MediaRecorder video capture. */
public final class CameraController implements CameraStillCaptureController.Host, CameraRecordingController.Host, CameraCaptureSettings.Host {
    public interface Listener {
        void onReady();
        void onError(String message);
        void onRecordingStarted();
        void onRecordingStopped(String savedLocation);
        void onImageCaptured(String savedLocation);
        void onImageCaptureError(String message);
    }

    private final Context context;
    private final CameraManager manager;
    private final CameraLensCatalog lensCatalog;
    private CameraVideoCapabilities videoCapabilities;
    private final CameraStillCaptureController stillCapture;
    private final CameraRecordingController recordingController;
    private final CameraCaptureSettings captureSettings;
    private CameraDevice device;
    private CameraCaptureSession session;
    private CaptureRequest.Builder request;
    private CameraCharacteristics characteristics;
    private StreamConfigurationMap streamMap;
    private String cameraId;
    private Surface previewSurface;
    private SurfaceHolder previewHolder;
    private Listener listener;
    private boolean closing;
    private Size requestedPreviewBufferSize;
    private boolean previewBufferReady;
    private CameraState rollbackCameraState;
    private boolean switchingCamera;

    private Size selectedSize;
    private int selectedFps = 30;
    private Range<Integer> selectedFpsRange;
    private long maxFrameDurationNs;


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

    public CameraController(Context context) {
        this.context = context.getApplicationContext();
        manager = (CameraManager) this.context.getSystemService(Context.CAMERA_SERVICE);
        lensCatalog = new CameraLensCatalog(this.context, manager);
        stillCapture = new CameraStillCaptureController(this);
        recordingController = new CameraRecordingController(this);
        captureSettings = new CameraCaptureSettings(this);
    }

    public void open(SurfaceHolder holder, Listener callback) {
        open(holder, null, callback);
    }

    public void open(SurfaceHolder holder, String preferredCameraId, Listener callback) {
        previewHolder = holder;
        previewSurface = holder == null ? null : holder.getSurface();
        listener = callback;
        closing = false;
        if (context.checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
            callback.onError(context.getString(R.string.camera_permission_missing));
            return;
        }
        try {
            List<String> availableIds = getAvailableLensIds();
            cameraId = preferredCameraId != null && availableIds.contains(preferredCameraId)
                    ? preferredCameraId : findBackCamera();
            characteristics = manager.getCameraCharacteristics(cameraId);
            streamMap = characteristics.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP);
            Long maxDuration = characteristics.get(CameraCharacteristics.SENSOR_INFO_MAX_FRAME_DURATION);
            maxFrameDurationNs = maxDuration == null ? 0L : maxDuration;
            stillCapture.start();
            selectedSize = getDefaultVideoSize();
            if (selectedSize == null) {
                callback.onError(context.getString(R.string.no_camera_video_sizes));
                return;
            }
            if (!configurePreviewBufferSize(selectedSize)) {
                callback.onError(context.getString(R.string.camera_preview_1080p_unavailable));
                return;
            }
            stillCapture.createImageReader(selectedSize);
            if (selectedSize != null) {
                selectedFps = getMaxFrameRate(selectedSize);
                selectedFpsRange = findFrameRateRange(selectedSize, selectedFps);
            }
            openSelectedDevice();
        } catch (Exception e) {
            callback.onError(context.getString(R.string.camera_unavailable_format, e.getMessage()));
        }
    }

    private void openSelectedDevice() throws CameraAccessException {
        final String requestId = cameraId;
        manager.openCamera(requestId, new CameraDevice.StateCallback() {
            @Override public void onOpened(CameraDevice camera) {
                if (closing || !requestId.equals(cameraId)) {
                    camera.close();
                    return;
                }
                device = camera;
                startPreview();
            }
            @Override public void onDisconnected(CameraDevice camera) {
                camera.close();
                if (device == camera) device = null;
                if (requestId.equals(cameraId)) handleCameraOpenFailure(context.getString(R.string.camera_disconnected));
            }
            @Override public void onError(CameraDevice camera, int error) {
                camera.close();
                if (device == camera) device = null;
                if (requestId.equals(cameraId)) {
                    handleCameraOpenFailure(context.getString(R.string.camera2_error_format, error));
                }
            }
        }, null);
    }

    public List<String> getAvailableLensIds() { return lensCatalog.getAvailableLensIds(); }

    public String getCurrentCameraId() {
        return cameraId;
    }

    public String getCurrentLensLabel() {
        return getLensLabel(cameraId);
    }

    public String getLensLabel(String id) { return lensCatalog.getLensLabel(id); }

    public String getLensDetails(String id) { return lensCatalog.getLensDetails(id); }

    public double getSensorAspectRatio() { return lensCatalog.getSensorAspectRatio(characteristics); }

    public boolean switchCamera(String nextCameraId) {
        if (nextCameraId == null || nextCameraId.equals(cameraId)) return true;
        if (isRecording() || closing || switchingCamera) return false;
        List<String> ids = getAvailableLensIds();
        if (!ids.contains(nextCameraId)) return false;

        CameraState previous = snapshotCameraState();
        try {
            CameraCharacteristics nextCharacteristics =
                    manager.getCameraCharacteristics(nextCameraId);
            StreamConfigurationMap nextMap =
                    nextCharacteristics.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP);
            if (nextMap == null || nextMap.getOutputSizes(MediaRecorder.class) == null) {
                notifyError(context.getString(R.string.selected_camera_no_video));
                return false;
            }

            // Validate the candidate while the current camera remains open.
            characteristics = nextCharacteristics;
            streamMap = nextMap;
            Long duration = nextCharacteristics.get(CameraCharacteristics.SENSOR_INFO_MAX_FRAME_DURATION);
            maxFrameDurationNs = duration == null ? 0L : duration;
            Size nextSize = findVideoSize(previous.selectedSize == null
                    ? null : formatSize(previous.selectedSize));
            if (nextSize == null) nextSize = getDefaultVideoSize();
            if (nextSize == null) {
                restoreCameraState(previous);
                notifyError(context.getString(R.string.selected_camera_no_video_modes));
                return false;
            }
            List<Integer> rates = getSupportedFrameRates(nextSize);
            int nextFps = rates.contains(previous.selectedFps)
                    ? previous.selectedFps : getMaxFrameRate(nextSize);
            Range<Integer> nextRange = findFrameRateRange(nextSize, nextFps);
            if (nextFps <= 0 || nextRange == null) {
                restoreCameraState(previous);
                notifyError(context.getString(R.string.selected_camera_no_fps));
                return false;
            }

            switchingCamera = true;
            rollbackCameraState = previous;
            if (session != null) {
                try { session.stopRepeating(); } catch (Exception ignored) { }
                session.close();
                session = null;
            }
            request = null;
            if (device != null) {
                CameraDevice previousDevice = device;
                device = null;
                previousDevice.close();
            }

            cameraId = nextCameraId;
            characteristics = nextCharacteristics;
            streamMap = nextMap;
            maxFrameDurationNs = duration == null ? 0L : duration;
            selectedSize = nextSize;
            selectedFps = nextFps;
            selectedFpsRange = nextRange;
            if (!configurePreviewBufferSize(selectedSize)) {
                throw new IllegalStateException(context.getString(R.string.camera_preview_1080p_unavailable));
            }
            stillCapture.recreateImageReader(selectedSize);
            openSelectedDevice();
            return true;
        } catch (Exception e) {
            String message = context.getString(R.string.camera_switch_failed_format, e.getMessage());
            if (switchingCamera) {
                restoreFailedCameraSwitch(previous, message);
            } else {
                restoreCameraState(previous);
                notifyError(message);
            }
            return false;
        }
    }

    private CameraState snapshotCameraState() {
        return new CameraState(cameraId, characteristics, streamMap, selectedSize,
                selectedFps, selectedFpsRange, maxFrameDurationNs);
    }

    private void restoreCameraState(CameraState state) {
        cameraId = state.cameraId;
        characteristics = state.characteristics;
        streamMap = state.streamMap;
        selectedSize = state.selectedSize;
        selectedFps = state.selectedFps;
        selectedFpsRange = state.selectedFpsRange;
        maxFrameDurationNs = state.maxFrameDurationNs;
    }

    private void restoreFailedCameraSwitch(CameraState previous, String message) {
        switchingCamera = false;
        rollbackCameraState = null;
        restoreCameraState(previous);
        if (!configurePreviewBufferSize(selectedSize)) {
            notifyError(message + " " + context.getString(R.string.camera_preview_1080p_unavailable));
            return;
        }
        stillCapture.recreateImageReader(selectedSize);
        try {
            if (device == null && !closing) openSelectedDevice();
        } catch (Exception reopenError) {
            notifyError(message + " " + context.getString(R.string.camera_previous_reopen_failed_format, reopenError.getMessage()));
            return;
        }
        notifyError(message + " " + context.getString(R.string.camera_switch_reverted));
    }

    private void handleCameraOpenFailure(String message) {
        if (switchingCamera && rollbackCameraState != null) {
            CameraState previous = rollbackCameraState;
            restoreFailedCameraSwitch(previous, message);
        } else {
            notifyError(message);
        }
    }

    private String findBackCamera() throws CameraAccessException { return lensCatalog.findBackCamera(); }

    public List<Size> getSupportedVideoSizes() {
        return videoCapabilities().getSupportedVideoSizes(characteristics, streamMap);
    }

    public Size getDefaultVideoSize() {
        return videoCapabilities().getDefaultVideoSize(characteristics, streamMap);
    }

    public Size findVideoSize(String value) {
        return videoCapabilities().findVideoSize(characteristics, streamMap, value);
    }

    public static String formatSize(Size size) {
        return size.getWidth() + "×" + size.getHeight();
    }

    public static String formatResolutionLabel(Size size) {
        if (size == null) return "N/A";
        int longSide = Math.max(size.getWidth(), size.getHeight());
        int shortSide = Math.min(size.getWidth(), size.getHeight());
        if (longSide >= 3800 && shortSide >= 2000) return "4K";
        if (longSide >= 2500 && shortSide >= 1300) return "1440p";
        if (longSide >= 1900 && shortSide >= 1000) return "1080p";
        if (longSide >= 1250 && shortSide >= 680) return "720p";
        if (longSide >= 800 && shortSide >= 430) return "480p";
        return formatSize(size);
    }

    public List<Integer> getSupportedFrameRates(Size size) {
        return videoCapabilities().getSupportedFrameRates(characteristics, streamMap, size);
    }

    public int getMaxFrameRate(Size size) {
        return videoCapabilities().getMaxFrameRate(characteristics, streamMap, size);
    }

    private Range<Integer> findFrameRateRange(Size size, int fps) {
        return videoCapabilities().findFrameRateRange(characteristics, streamMap, size, fps);
    }

    private int recommendedVideoBitRate(Size size, int fps) {
        return videoCapabilities().recommendedVideoBitRate(size, fps);
    }

    private CameraVideoCapabilities videoCapabilities() {
        if (videoCapabilities == null) videoCapabilities = new CameraVideoCapabilities();
        return videoCapabilities;
    }

    public boolean setVideoMode(Size size, int fps) {
        if (size == null || !getSupportedVideoSizes().contains(size)
                || !getSupportedFrameRates(size).contains(fps)) return false;
        Range<Integer> range = findFrameRateRange(size, fps);
        if (range == null) return false;
        Size previousSize = selectedSize;
        int previousFps = selectedFps;
        Range<Integer> previousRange = selectedFpsRange;
        boolean sizeChanged = selectedSize == null || !selectedSize.equals(size);
        selectedSize = size;
        selectedFps = fps;
        selectedFpsRange = range;
        if (sizeChanged) {
            boolean restartPreview = device != null && session != null && !isRecording();
            if (restartPreview) {
                try { session.stopRepeating(); } catch (Exception ignored) { }
                session.close();
                session = null;
                request = null;
            }
            if (!configurePreviewBufferSize(size)) {
                selectedSize = previousSize;
                selectedFps = previousFps;
                selectedFpsRange = previousRange;
                if (previousSize != null) configurePreviewBufferSize(previousSize);
                if (restartPreview) startPreview();
                return false;
            }
            stillCapture.recreateImageReader(size);
            if (restartPreview) startPreview();
        }
        applyCurrentRequest();
        return true;
    }

    public Size getSelectedVideoSize() { return selectedSize; }
    public int getSelectedFrameRate() { return selectedFps; }
    public boolean isRecording() { return recordingController.isRecording(); }
    public boolean isCaptureSessionReady() { return device != null && session != null; }

    public boolean supportsManualIso() { return captureSettings.supportsManualIso(); }
    public boolean supportsManualExposure() { return captureSettings.supportsManualExposure(); }
    public Range<Integer> isoRange() { return captureSettings.isoRange(); }
    public Range<Long> exposureRange() { return captureSettings.exposureRange(); }
    public int[] supportedAwbModes() { return captureSettings.supportedAwbModes(); }
    public int[] supportedEffectModes() { return captureSettings.supportedEffectModes(); }
    public boolean supportsManualFocus() { return captureSettings.supportsManualFocus(); }
    public float minimumFocusDistance() { return captureSettings.minimumFocusDistance(); }

    public void setManualFocus(boolean enabled, float distanceDiopters) {
        captureSettings.setManualFocus(enabled, distanceDiopters);
        applyCurrentRequest();
    }

    public void setColorEffectMode(int mode) {
        captureSettings.setColorEffectMode(mode);
        applyCurrentRequest();
    }

    public void setManualIso(boolean enabled, int value) {
        captureSettings.setManualIso(enabled, value);
        applyCurrentRequest();
    }

    public void setManualExposure(boolean enabled, long valueNs) {
        captureSettings.setManualExposure(enabled, valueNs);
        applyCurrentRequest();
    }

    public void setWhiteBalanceMode(int mode) {
        captureSettings.setWhiteBalanceMode(mode);
        applyCurrentRequest();
    }

    public void onPreviewSurfaceChanged(int width, int height) {
        if (requestedPreviewBufferSize == null) return;
        previewBufferReady = width == requestedPreviewBufferSize.getWidth()
                && height == requestedPreviewBufferSize.getHeight();
        if (previewBufferReady && device != null && session == null && !isRecording()) {
            startPreview();
        }
    }

    private void startPreview() {
        if (device == null || previewSurface == null || !previewSurface.isValid()
                || !previewBufferReady || session != null) return;
        try {
            final CameraDevice sessionDevice = device;
            CaptureRequest.Builder previewRequest = sessionDevice.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW);
            previewRequest.addTarget(previewSurface);
            List<Surface> outputs = new ArrayList<>();
            outputs.add(previewSurface);
            Surface imageSurface = stillCapture.surface();
            if (imageSurface != null) outputs.add(imageSurface);
            applySettings(previewRequest);
            device.createCaptureSession(outputs, new CameraCaptureSession.StateCallback() {
                @Override public void onConfigured(CameraCaptureSession configured) {
                    if (device != sessionDevice || closing) {
                        configured.close();
                        return;
                    }
                    session = configured;
                    request = previewRequest;
                    applyCurrentRequest();
                    if (switchingCamera) {
                        switchingCamera = false;
                        rollbackCameraState = null;
                    }
                    if (listener != null) listener.onReady();
                }
                @Override public void onConfigureFailed(CameraCaptureSession failed) {
                    failed.close();
                    if (device != sessionDevice || closing) return;
                    session = null;
                    if (switchingCamera) {
                        device.close();
                        device = null;
                        handleCameraOpenFailure(context.getString(R.string.camera_preview_config_failed));
                    } else {
                        notifyError(context.getString(R.string.camera_preview_config_failed));
                    }
                }
            }, null);
        } catch (Exception e) {
            if (switchingCamera) {
                if (device != null) {
                    device.close();
                    device = null;
                }
                handleCameraOpenFailure(context.getString(R.string.camera_preview_start_failed_format, e.getMessage()));
            } else {
                notifyError(context.getString(R.string.camera_preview_start_failed_format, e.getMessage()));
            }
        }
    }

    public Range<Integer> exposureCompensationRange() {
        return captureSettings.exposureCompensationRange();
    }

    public float exposureCompensationStep() {
        return captureSettings.exposureCompensationStep();
    }

    public boolean supportsExposureCompensation() {
        return captureSettings.supportsExposureCompensation();
    }

    public boolean supportsAeLock() {
        return captureSettings.supportsAeLock();
    }

    public void setExposureCompensation(int steps) {
        captureSettings.setExposureCompensation(steps);
        applyCurrentRequest();
    }

    public void setAeLock(boolean locked) {
        captureSettings.setAeLock(locked);
        applyCurrentRequest();
    }

    private void applySettings(CaptureRequest.Builder builder) {
        captureSettings.applyTo(builder);
    }

    private void applyCurrentRequest() {
        if (recordingController.isRecordingActive() || session == null || request == null) return;
        try {
            applySettings(request);
            session.setRepeatingRequest(request.build(), null, null);
        } catch (Exception e) {
            notifyError(context.getString(R.string.camera_settings_rejected_format, e.getMessage()));
        }
    }

    private boolean configurePreviewBufferSize(Size videoSize) {
        if (previewHolder == null || streamMap == null || videoSize == null) return false;
        Size[] previewSizes = streamMap.getOutputSizes(SurfaceHolder.class);
        if (previewSizes == null || previewSizes.length == 0) return false;
        double targetRatio = (double) videoSize.getWidth() / videoSize.getHeight();
        Size best = null;
        double bestRatioDelta = Double.MAX_VALUE;
        long bestArea = -1L;
        for (Size candidate : previewSizes) {
            if (candidate.getWidth() > 1920 || candidate.getHeight() > 1080) continue;
            double ratio = (double) candidate.getWidth() / candidate.getHeight();
            double delta = Math.abs(ratio - targetRatio);
            long area = (long) candidate.getWidth() * candidate.getHeight();
            if (delta < bestRatioDelta - 0.0001
                    || (Math.abs(delta - bestRatioDelta) <= 0.0001 && area > bestArea)) {
                best = candidate;
                bestRatioDelta = delta;
                bestArea = area;
            }
        }
        if (best == null) {
            requestedPreviewBufferSize = null;
            previewBufferReady = false;
            return false;
        }

        requestedPreviewBufferSize = best;
        android.graphics.Rect frame = previewHolder.getSurfaceFrame();
        previewBufferReady = frame.width() == best.getWidth()
                && frame.height() == best.getHeight();
        if (!previewBufferReady) {
            previewHolder.setFixedSize(best.getWidth(), best.getHeight());
        }
        return true;
    }

    public void captureStill() {
        stillCapture.captureStill();
    }

    public void startRecording(boolean withAudio) {
        recordingController.startRecording(withAudio);
    }

    public void stopRecording() {
        recordingController.stopRecording();
    }

    private int getOutputOrientation() {
        int rotation = 0;
        WindowManager wm = (WindowManager) context.getSystemService(Context.WINDOW_SERVICE);
        if (wm != null && wm.getDefaultDisplay() != null) {
            switch (wm.getDefaultDisplay().getRotation()) {
                case Surface.ROTATION_90: rotation = 90; break;
                case Surface.ROTATION_180: rotation = 180; break;
                case Surface.ROTATION_270: rotation = 270; break;
                default: rotation = 0;
            }
        }
        Integer sensor = characteristics == null ? 0 : characteristics.get(CameraCharacteristics.SENSOR_ORIENTATION);
        int sensorOrientation = sensor == null ? 0 : sensor;
        Integer facing = characteristics == null
                ? null : characteristics.get(CameraCharacteristics.LENS_FACING);
        boolean frontFacing = facing != null
                && facing == CameraCharacteristics.LENS_FACING_FRONT;
        return frontFacing
                ? (sensorOrientation + rotation) % 360
                : (sensorOrientation - rotation + 360) % 360;
    }

    public void close() {
        closing = true;
        recordingController.close();
        if (session != null) {
            session.close();
            session = null;
        }
        if (device != null) {
            device.close();
            device = null;
        }
        request = null;
        stillCapture.close(context.getString(R.string.frame_grab_cancelled));
        requestedPreviewBufferSize = null;
        previewBufferReady = false;
        rollbackCameraState = null;
        switchingCamera = false;
    }




    @Override public CameraCharacteristics captureSettingsCharacteristics() { return characteristics; }
    @Override public int captureSettingsFrameRate() { return selectedFps; }
    @Override public Range<Integer> captureSettingsFrameRateRange() { return selectedFpsRange; }
    @Override public long captureSettingsMaximumFrameDurationNs() { return maxFrameDurationNs; }

    @Override public Context recordingContext() { return context; }
    @Override public CameraDevice recordingDevice() { return device; }
    @Override public CameraCaptureSession recordingSession() { return session; }
    @Override public void setRecordingSession(CameraCaptureSession value) { session = value; }
    @Override public void setRecordingRequest(CaptureRequest.Builder value) { request = value; }
    @Override public Surface recordingPreviewSurface() { return previewSurface; }
    @Override public Surface recordingImageSurface() { return stillCapture.surface(); }
    @Override public Size recordingSelectedSize() { return selectedSize; }
    @Override public int recordingFrameRate() { return selectedFps; }
    @Override public Range<Integer> recordingFrameRateRange() { return selectedFpsRange; }
    @Override public boolean isRecordingPreviewBufferReady() { return previewBufferReady; }
    @Override public boolean isVideoModeStillSupported(Size size, int fps) {
        return getSupportedVideoSizes().contains(size) && getSupportedFrameRates(size).contains(fps);
    }
    @Override public boolean isCameraClosing() { return closing; }
    @Override public void applyRecordingSettings(CaptureRequest.Builder builder) { applySettings(builder); }
    @Override public int recordingOutputOrientation() { return getOutputOrientation(); }
    @Override public int recommendedRecordingBitRate(Size size, int fps) {
        return recommendedVideoBitRate(size, fps);
    }
    @Override public void restartCameraPreview() { startPreview(); }
    @Override public void notifyRecordingCameraError(String message) { notifyError(message); }
    @Override public void onVideoRecordingStarted() {
        if (listener != null) listener.onRecordingStarted();
    }
    @Override public void onVideoRecordingStopped(String location) {
        if (listener != null) listener.onRecordingStopped(location);
    }

    @Override public Context captureContext() { return context; }
    @Override public StreamConfigurationMap captureStreamMap() { return streamMap; }
    @Override public CameraDevice captureDevice() { return device; }
    @Override public CameraCharacteristics captureCharacteristics() { return characteristics; }
    @Override public CameraCaptureSession captureSession() { return session; }
    @Override public CaptureRequest.Builder captureRequest() { return request; }
    @Override public boolean captureIsRecording() { return recordingController.isRecordingActive(); }
    @Override public boolean captureIsRecordingStarting() { return recordingController.isStarting(); }
    @Override public boolean captureIsManualFocus() { return captureSettings.isManualFocus(); }
    @Override public void applyCaptureSettings(CaptureRequest.Builder builder) { applySettings(builder); }
    @Override public int captureOutputOrientation() { return getOutputOrientation(); }
    @Override public void notifyCaptureCameraError(String message) { notifyError(message); }
    @Override public void onCapturedImage(String location) {
        if (listener != null) listener.onImageCaptured(location);
    }
    @Override public void onCaptureImageError(String message) {
        if (listener != null) listener.onImageCaptureError(message);
    }

    private void notifyError(String message) {
        if (listener != null) listener.onError(message);
    }
}
