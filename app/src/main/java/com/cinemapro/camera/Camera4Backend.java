package com.cinemapro.camera;

import android.Manifest;
import android.content.ContentValues;
import android.content.Context;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.graphics.Rect;
import android.hardware.Sensor;
import android.hardware.SensorManager;
import android.hardware.camera2.CameraAccessException;
import android.hardware.camera2.CameraCharacteristics;
import android.hardware.camera2.CameraCaptureSession;
import android.hardware.camera2.CameraConstrainedHighSpeedCaptureSession;
import android.hardware.camera2.CameraDevice;
import android.hardware.camera2.CaptureRequest;
import android.hardware.camera2.CameraManager;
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
import android.util.SizeF;
import android.view.Surface;
import android.view.SurfaceHolder;
import android.view.WindowManager;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.Date;
import java.util.TreeSet;
import java.text.SimpleDateFormat;
import java.util.List;
import java.util.Locale;

/**
 * Camera4's independent capture backend.
 *
 * Camera2Controller is used only as a capability/settings and still-image helper. This class
 * owns Camera4's CameraDevice, CameraCaptureSession, GPU frame pipeline and MediaRecorder path.
 * Camera2Engine continues to instantiate the original CameraController directly.
 */
public final class Camera4Backend implements CameraBackend {
    private final Context context;
    private final CameraManager cameraManager;
    private final CameraController capabilities;
    private final SharedPreferences camera4Preferences;
    private final SensorManager sensorManager;

    private Listener listener;
    private SurfaceHolder previewHolder;
    private Surface previewSurface;
    private Surface cameraInputSurface;
    private CameraDevice device;
    private CameraCaptureSession session;
    private CameraConstrainedHighSpeedCaptureSession highSpeedSession;
    private CaptureRequest.Builder repeatingRequest;
    private Camera4GpuFramePipeline gpuPipeline;
    private HandlerThread cameraThread;
    private Handler cameraHandler;
    private volatile Camera4GyroStabilizer gyroStabilizer;
    private Sensor gyroSensor;
    private boolean gyroListenerRegistered;
    private boolean gyroStabilizationAvailable;
    private String gyroUnavailableReason = "Not initialized";
    private boolean gyroStabilizationEnabled;

    private String cameraId;
    private Size selectedSize;
    private int selectedFps;
    private Range<Integer> selectedHighSpeedRange;
    private boolean selectedHighSpeed;
    private boolean closing;
    private boolean awaitingDeviceClose;
    private boolean openingCamera;
    private boolean pendingCameraOpen;
    private boolean recording;
    private boolean recordingStarting;
    private Runnable pendingCloseCallback;
    private volatile Camera4GpuFramePipeline.FrameStatistics latestGpuStatistics;

    private MediaRecorder recorder;
    private ParcelFileDescriptor outputDescriptor;
    private Uri outputUri;
    private File outputFile;

    public Camera4Backend(Context context) {
        this.context = context.getApplicationContext();
        this.cameraManager = (CameraManager) this.context.getSystemService(Context.CAMERA_SERVICE);
        this.capabilities = new CameraController(this.context);
        this.camera4Preferences = this.context.getSharedPreferences(
                "camera4_settings", Context.MODE_PRIVATE);
        this.sensorManager = (SensorManager) this.context.getSystemService(Context.SENSOR_SERVICE);
        this.gyroStabilizationEnabled = camera4Preferences.getBoolean(
                "gyro_stabilization_enabled", false);
    }

    @Override
    public void open(SurfaceHolder holder, String preferredCameraId, Listener callback) {
        listener = callback;
        previewHolder = holder;
        previewSurface = holder == null ? null : holder.getSurface();
        closing = false;

        if (listener == null) return;
        if (context.checkSelfPermission(Manifest.permission.CAMERA)
                != PackageManager.PERMISSION_GRANTED) {
            notifyError(context.getString(R.string.camera_permission_missing));
            return;
        }
        if (previewHolder == null || !isValid(previewSurface)) {
            notifyError(context.getString(R.string.camera_unavailable_format,
                    "Preview surface is unavailable."));
            return;
        }

        try {
            capabilities.initializeForExternalCapture(holder, preferredCameraId, listener);
            cameraId = capabilities.getCurrentCameraId();
            List<Size> sizes = getSupportedVideoSizes();
            if (sizes.isEmpty()) {
                throw new IllegalStateException(
                        "No SurfaceTexture output has a supported AVC encoder mode.");
            }
            selectedSize = capabilities.getSelectedVideoSize();
            if (selectedSize == null || !sizes.contains(selectedSize)) selectedSize = sizes.get(0);
            List<Integer> rates = getSupportedFrameRates(selectedSize);
            selectedFps = rates.isEmpty() ? 0 : capabilities.getSelectedFrameRate();
            if (selectedFps <= 0 || !rates.contains(selectedFps)) {
                selectedFps = getMaxFrameRate(selectedSize);
            }
            if (selectedFps <= 0 || !setVideoMode(selectedSize, selectedFps)) {
                throw new IllegalStateException(context.getString(R.string.selected_camera_no_fps));
            }

            cameraThread = new HandlerThread("CinemaProCamera4Capture");
            cameraThread.start();
            cameraHandler = new Handler(cameraThread.getLooper());
            configureGyroStabilizer();
            startGpuPipeline();
        } catch (Exception e) {
            stopGyroStabilizer();
            capabilities.closeExternalCaptureResources();
            if (cameraThread != null) {
                cameraThread.quitSafely();
                cameraThread = null;
                cameraHandler = null;
            }
            notifyError(context.getString(R.string.camera_unavailable_format, e.getMessage()));
        }
    }

    private void configureGyroStabilizer() {
        stopGyroStabilizer();
        gyroUnavailableReason = "Gyroscope or camera calibration unavailable";
        if (sensorManager == null || cameraHandler == null || selectedSize == null) {
            gyroUnavailableReason = "Sensor service or camera mode unavailable";
            return;
        }
        Sensor gyroscope = sensorManager.getDefaultSensor(Sensor.TYPE_GYROSCOPE);
        if (gyroscope == null) {
            gyroUnavailableReason = "Device has no gyroscope sensor";
            return;
        }
        try {
            CameraCharacteristics characteristics = cameraManager.getCameraCharacteristics(cameraId);
            Integer timestampSource = characteristics.get(CameraCharacteristics.SENSOR_INFO_TIMESTAMP_SOURCE);
            if (timestampSource == null || timestampSource
                    != CameraCharacteristics.SENSOR_INFO_TIMESTAMP_SOURCE_REALTIME) {
                gyroUnavailableReason = "Camera timestamps do not advertise a shared real-time clock";
                return;
            }
            Rect activeArray = characteristics.get(CameraCharacteristics.SENSOR_INFO_ACTIVE_ARRAY_SIZE);
            if (activeArray == null || activeArray.width() <= 0 || activeArray.height() <= 0) {
                gyroUnavailableReason = "Camera active-array calibration is missing";
                return;
            }

            float fx, fy, cx, cy;
            float[] calibration = characteristics.get(CameraCharacteristics.LENS_INTRINSIC_CALIBRATION);
            if (calibration != null && calibration.length >= 4
                    && calibration[0] > 0f && calibration[1] > 0f) {
                fx = calibration[0];
                fy = calibration[1];
                cx = calibration[2];
                cy = calibration[3];
            } else {
                float[] focalLengths = characteristics.get(
                        CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS);
                SizeF physicalSize = characteristics.get(CameraCharacteristics.SENSOR_INFO_PHYSICAL_SIZE);
                if (focalLengths == null || focalLengths.length == 0 || physicalSize == null
                        || physicalSize.getWidth() <= 0f || physicalSize.getHeight() <= 0f) {
                    gyroUnavailableReason = "Lens intrinsics and physical sensor size are unavailable";
                    return;
                }
                fx = focalLengths[0] / physicalSize.getWidth() * activeArray.width();
                fy = focalLengths[0] / physicalSize.getHeight() * activeArray.height();
                cx = activeArray.exactCenterX();
                cy = activeArray.exactCenterY();
            }

            // Camera stream outputs are center-cropped to the selected aspect ratio.
            // Scale intrinsics against that effective sensor region rather than the full
            // active array, otherwise 16:9 stabilization can drift on 4:3 sensors.
            float cropLeft = activeArray.left;
            float cropTop = activeArray.top;
            float cropWidth = activeArray.width();
            float cropHeight = activeArray.height();
            float activeRatio = cropWidth / cropHeight;
            float outputRatio = selectedSize.getWidth() / (float) selectedSize.getHeight();
            if (activeRatio > outputRatio) {
                float effectiveWidth = cropHeight * outputRatio;
                cropLeft += (cropWidth - effectiveWidth) * 0.5f;
                cropWidth = effectiveWidth;
            } else if (activeRatio < outputRatio) {
                float effectiveHeight = cropWidth / outputRatio;
                cropTop += (cropHeight - effectiveHeight) * 0.5f;
                cropHeight = effectiveHeight;
            }
            float scaleX = selectedSize.getWidth() / cropWidth;
            float scaleY = selectedSize.getHeight() / cropHeight;
            float[] intrinsics = {
                    fx * scaleX, fy * scaleY,
                    (cx - cropLeft) * scaleX,
                    (cy - cropTop) * scaleY
            };
            Integer orientation = characteristics.get(CameraCharacteristics.SENSOR_ORIENTATION);
            Integer facing = characteristics.get(CameraCharacteristics.LENS_FACING);
            Camera4GyroStabilizer stabilizer = new Camera4GyroStabilizer(
                    intrinsics, selectedSize.getWidth(), selectedSize.getHeight(),
                    orientation == null ? 0 : orientation,
                    facing != null && facing == CameraCharacteristics.LENS_FACING_FRONT);
            gyroStabilizer = stabilizer;
            gyroSensor = gyroscope;
            gyroStabilizationAvailable = true;
            gyroUnavailableReason = "";
            stabilizer.setEnabled(gyroStabilizationEnabled);
            if (gyroStabilizationEnabled && !registerGyroSensor()) {
                gyroStabilizationAvailable = false;
                gyroUnavailableReason = "Gyroscope listener registration failed";
                gyroStabilizationEnabled = false;
                camera4Preferences.edit().putBoolean("gyro_stabilization_enabled", false).apply();
                stabilizer.setEnabled(false);
            }
        } catch (Exception e) {
            gyroStabilizer = null;
            gyroStabilizationAvailable = false;
            gyroUnavailableReason = "Calibration discovery failed: " + e.getMessage();
        }
    }

    private boolean registerGyroSensor() {
        Camera4GyroStabilizer current = gyroStabilizer;
        if (current == null || gyroSensor == null || sensorManager == null || cameraHandler == null) {
            return false;
        }
        if (gyroListenerRegistered) return true;
        gyroListenerRegistered = sensorManager.registerListener(current, gyroSensor,
                SensorManager.SENSOR_DELAY_FASTEST, cameraHandler);
        return gyroListenerRegistered;
    }

    private void stopGyroStabilizer() {
        Camera4GyroStabilizer current = gyroStabilizer;
        if (current != null && sensorManager != null && gyroListenerRegistered) {
            sensorManager.unregisterListener(current);
        }
        gyroListenerRegistered = false;
        gyroSensor = null;
        gyroStabilizer = null;
        gyroStabilizationAvailable = false;
    }

    @Override public String getCamera4Diagnostics() {
        Camera4GpuFramePipeline.FrameStatistics stats = latestGpuStatistics;
        String mode = selectedHighSpeed ? "CONSTRAINED HIGH SPEED" : "REGULAR";
        String gyro = isGyroStabilizationEnabled() ? "ON"
                : (isGyroStabilizationAvailable() ? "OFF" : "UNAVAILABLE");
        String gyroReason = gyroStabilizationAvailable ? "" : gyroUnavailableReason;
        Camera4GyroStabilizer stabilizer = gyroStabilizer;
        long gyroSynced = stabilizer == null ? 0L : stabilizer.getSynchronizedFrameCount();
        long gyroUnsynced = stabilizer == null ? 0L : stabilizer.getUnsynchronizedFrameCount();
        if (stats == null) {
            return "CAMERA4 GPU DIAGNOSTICS\n"
                    + "Mode: " + mode + "\n"
                    + "Requested rate: " + selectedFps + " FPS\n"
                    + "GPU pipeline: waiting for camera frames\n"
                    + "Gyro stabilization: " + gyro + "\n"
                    + (gyroReason.isEmpty() ? "" : "Gyro unavailable reason: " + gyroReason + "\n")
                    + "Gyro frame sync: " + gyroSynced + " aligned / "
                    + gyroUnsynced + " unsynchronized";
        }
        return String.format(Locale.US,
                "CAMERA4 GPU DIAGNOSTICS\nMode: %s\nRequested rate: %d FPS"
                        + "\nPreview surface rate: %.1f FPS"
                        + "\nEncoder surface rate: %.1f FPS"
                        + "\nFrames received: %d"
                        + "\nGPU output frames: %d"
                        + "\nPreview frames: %d"
                        + "\nEncoder surface frames: %d"
                        + "\nEstimated source frame gaps: %d"
                        + "\nGPU texture buffers: %d\nGyro stabilization: %s"
                        + "\nGyro unavailable reason: %s"
                        + "\nGyro frame sync: %d aligned / %d unsynchronized",
                mode, selectedFps, stats.previewFramesPerSecond,
                stats.encoderSurfaceFramesPerSecond, stats.receivedFrames,
                stats.renderedFrames, stats.previewFrames, stats.encoderSurfaceFrames,
                stats.estimatedSkippedFrames, stats.textureBufferCount,
                gyro, gyroReason.isEmpty() ? "N/A" : gyroReason,
                gyroSynced, gyroUnsynced);
    }

    @Override public boolean isGyroStabilizationAvailable() {
        return gyroStabilizationAvailable;
    }

    @Override public boolean isGyroStabilizationEnabled() {
        return gyroStabilizationAvailable && gyroStabilizationEnabled;
    }

    @Override public void setGyroStabilizationEnabled(boolean enabled) {
        if (enabled && !gyroStabilizationAvailable) {
            notifyError("Camera4 gyro stabilization is unavailable: sensor or calibration data missing.");
            return;
        }
        Camera4GyroStabilizer current = gyroStabilizer;
        if (current == null) return;

        if (!enabled && gyroListenerRegistered && sensorManager != null) {
            sensorManager.unregisterListener(current);
            gyroListenerRegistered = false;
        }
        current.setEnabled(enabled);
        if (enabled && !registerGyroSensor()) {
            current.setEnabled(false);
            gyroStabilizationEnabled = false;
            gyroStabilizationAvailable = false;
            camera4Preferences.edit().putBoolean("gyro_stabilization_enabled", false).apply();
            notifyError("Camera4 could not register the gyroscope sensor listener.");
            return;
        }

        gyroStabilizationEnabled = enabled;
        if (gpuPipeline != null) {
            gpuPipeline.setFrameTransformProvider(enabled ? current::getTextureMatrix : null);
        }
        camera4Preferences.edit().putBoolean("gyro_stabilization_enabled", enabled).apply();
    }

    private void startGpuPipeline() {
        if (closing || !isValid(previewSurface) || selectedSize == null) {
            notifyError("Camera4 cannot start because its preview or video mode is unavailable.");
            return;
        }
        if (gpuPipeline != null) gpuPipeline.close();
        latestGpuStatistics = null;
        gpuPipeline = new Camera4GpuFramePipeline(
                selectedSize.getWidth(), selectedSize.getHeight(), selectedFps,
                previewSurface, null, new Camera4GpuFramePipeline.Listener() {
            @Override public void onInputSurfaceReady(Surface inputSurface) {
                if (closing) {
                    inputSurface.release();
                    return;
                }
                cameraInputSurface = inputSurface;
                openSelectedCamera();
            }

            @Override public void onStatistics(Camera4GpuFramePipeline.FrameStatistics statistics) {
                latestGpuStatistics = statistics;
            }

            @Override public void onError(String message) {
                if (!closing) {
                    notifyError(message);
                    if (recording || recordingStarting) failRecording(message);
                }
            }
        });
        Camera4GyroStabilizer stabilizer = gyroStabilizer;
        if (stabilizer != null && gyroStabilizationEnabled) {
            gpuPipeline.setFrameTransformProvider(stabilizer::getTextureMatrix);
        } else {
            gpuPipeline.setFrameTransformProvider(null);
        }
    }

    private void openSelectedCamera() {
        if (closing || cameraHandler == null || !isValid(cameraInputSurface)) return;
        if (awaitingDeviceClose) {
            pendingCameraOpen = true;
            return;
        }
        try {
            openingCamera = true;
            cameraManager.openCamera(cameraId, new CameraDevice.StateCallback() {
                @Override public void onOpened(CameraDevice camera) {
                    openingCamera = false;
                    if (closing || !cameraId.equals(camera.getId())) {
                        camera.close();
                        return;
                    }
                    device = camera;
                    createPreviewSession();
                }

                @Override public void onDisconnected(CameraDevice camera) {
                    openingCamera = false;
                    camera.close();
                    if (device == camera) device = null;
                    if (!closing) failCameraOpen(context.getString(R.string.camera_disconnected));
                }

                @Override public void onError(CameraDevice camera, int error) {
                    openingCamera = false;
                    camera.close();
                    if (device == camera) device = null;
                    if (!closing) {
                        failCameraOpen(context.getString(R.string.camera2_error_format, error));
                    }
                }

                @Override public void onClosed(CameraDevice camera) {
                    openingCamera = false;
                    if (awaitingDeviceClose) {
                        awaitingDeviceClose = false;
                        if (pendingCameraOpen && !closing) {
                            pendingCameraOpen = false;
                            openSelectedCamera();
                        }
                    }
                    if (pendingCloseCallback != null) {
                        completePendingCloseCallback();
                    }
                }
            }, cameraHandler);
        } catch (Exception e) {
            openingCamera = false;
            failCameraOpen(context.getString(R.string.camera_unavailable_format, e.getMessage()));
            if (closing && pendingCloseCallback != null) completePendingCloseCallback();
        }
    }

    private void completePendingCloseCallback() {
        Runnable callback = pendingCloseCallback;
        pendingCloseCallback = null;
        if (cameraThread != null) {
            cameraThread.quitSafely();
            cameraThread = null;
            cameraHandler = null;
        }
        if (callback != null) callback.run();
    }

    @Override
    public void close(Runnable onClosed) {
        boolean waitForDevice = device != null || openingCamera || awaitingDeviceClose;
        pendingCloseCallback = onClosed;
        close();
        if (!waitForDevice) completePendingCloseCallback();
    }

    private void createPreviewSession() {
        if (closing || device == null || !isValid(cameraInputSurface)) return;
        try {
            List<Surface> outputs = new ArrayList<>();
            outputs.add(cameraInputSurface);
            if (!selectedHighSpeed) {
                Surface stillSurface = capabilities.getExternalStillCaptureSurface();
                if (isValid(stillSurface)) outputs.add(stillSurface);
            }

            CameraDevice sessionDevice = device;
            CaptureRequest.Builder request = sessionDevice.createCaptureRequest(
                    CameraDevice.TEMPLATE_RECORD);
            request.addTarget(cameraInputSurface);
            if (selectedHighSpeed) {
                if (selectedHighSpeedRange == null) {
                    throw new IllegalStateException("Camera4 high-speed FPS range is unavailable.");
                }
                request.set(CaptureRequest.CONTROL_MODE, CaptureRequest.CONTROL_MODE_AUTO);
                request.set(CaptureRequest.CONTROL_AE_MODE, CaptureRequest.CONTROL_AE_MODE_ON);
                request.set(CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE, selectedHighSpeedRange);
            } else {
                capabilities.applySettingsToExternalRequest(request);
            }

            CameraCaptureSession.StateCallback callback = new CameraCaptureSession.StateCallback() {
                @Override public void onConfigured(CameraCaptureSession configured) {
                    if (closing || device != sessionDevice) {
                        configured.close();
                        return;
                    }
                    session = configured;
                    repeatingRequest = request;
                    try {
                        if (selectedHighSpeed) {
                            if (!(configured instanceof CameraConstrainedHighSpeedCaptureSession)) {
                                throw new IllegalStateException(
                                        "Camera did not create a constrained high-speed session.");
                            }
                            highSpeedSession = (CameraConstrainedHighSpeedCaptureSession) configured;
                            List<CaptureRequest> burst =
                                    highSpeedSession.createHighSpeedRequestList(request.build());
                            configured.setRepeatingBurst(burst, null, cameraHandler);
                        } else {
                            highSpeedSession = null;
                            configured.setRepeatingRequest(request.build(), null, cameraHandler);
                        }
                        notifyReady();
                    } catch (Exception e) {
                        configured.close();
                        session = null;
                        highSpeedSession = null;
                        repeatingRequest = null;
                        failCameraOpen("Camera4 could not start its GPU preview: " + e.getMessage());
                    }
                }

                @Override public void onConfigureFailed(CameraCaptureSession failed) {
                    failed.close();
                    if (!closing && device == sessionDevice) {
                        session = null;
                        highSpeedSession = null;
                        repeatingRequest = null;
                        failCameraOpen(selectedHighSpeed
                                ? "Camera4 constrained high-speed session configuration failed."
                                : "Camera4 camera session configuration failed.");
                    }
                }
            };

            if (selectedHighSpeed) {
                sessionDevice.createConstrainedHighSpeedCaptureSession(outputs, callback, cameraHandler);
            } else {
                sessionDevice.createCaptureSession(outputs, callback, cameraHandler);
            }
        } catch (Exception e) {
            failCameraOpen("Camera4 preview setup failed: " + e.getMessage());
        }
    }

    private void failCameraOpen(String message) {
        if (closing) return;
        notifyError(message);
        boolean hadRecording = recording || recordingStarting;
        if (hadRecording) {
            // Detach the encoder input and finalize any recoverable partial clip.
            finalizeRecording(true, false);
        }
        closeCaptureDevice();
        if (!hadRecording && gpuPipeline != null) {
            gpuPipeline.close();
            gpuPipeline = null;
        }
        stopGyroStabilizer();
    }

    private void notifyReady() {
        if (listener != null) listener.onReady();
    }

    private void notifyError(String message) {
        if (listener != null) listener.onError(message);
    }

    private void closeCaptureDevice() {
        if (session != null) {
            try { session.stopRepeating(); } catch (Exception ignored) { }
            session.close();
            session = null;
        }
        repeatingRequest = null;
        highSpeedSession = null;
        if (device != null) {
            CameraDevice oldDevice = device;
            device = null;
            awaitingDeviceClose = true;
            oldDevice.close();
        }
        cameraInputSurface = null;
    }

    private void restartCaptureForCurrentMode() {
        closeCaptureDevice();
        if (gpuPipeline != null) {
            gpuPipeline.close();
            gpuPipeline = null;
        }
        if (cameraHandler != null) startGpuPipeline();
    }

    @Override
    public void close() {
        if (closing) return;
        boolean waitForDeviceClose = pendingCloseCallback != null
                && (device != null || openingCamera || awaitingDeviceClose);
        closing = true;

        if (session != null) {
            try { session.stopRepeating(); } catch (Exception ignored) { }
            session.close();
            session = null;
        }
        repeatingRequest = null;
        if (device != null) {
            device.close();
            device = null;
        }
        cameraInputSurface = null;

        if (recording || recordingStarting) {
            finalizeRecording(false, false);
        } else {
            releaseRecorder();
            publishOutput(false);
            clearOutputReferences();
            if (gpuPipeline != null) {
                gpuPipeline.close();
                gpuPipeline = null;
            }
        }
        stopGyroStabilizer();
        capabilities.closeExternalCaptureResources();
        if (cameraThread != null && !waitForDeviceClose) {
            cameraThread.quitSafely();
            cameraThread = null;
            cameraHandler = null;
        }
    }

    @Override public List<String> getAvailableLensIds() {
        return capabilities.getAvailableLensIds();
    }
    @Override public String getCurrentCameraId() { return capabilities.getCurrentCameraId(); }
    @Override public String getCurrentLensLabel() { return capabilities.getCurrentLensLabel(); }
    @Override public String getLensLabel(String id) { return capabilities.getLensLabel(id); }
    @Override public String getLensDetails(String id) { return capabilities.getLensDetails(id); }
    @Override public double getSensorAspectRatio() { return capabilities.getSensorAspectRatio(); }

    @Override
    public boolean switchCamera(String nextCameraId) {
        if (nextCameraId == null || nextCameraId.equals(cameraId)) return true;
        if (isRecording() || closing || device == null) return false;

        String previousCameraId = cameraId;
        Size previousSize = selectedSize;
        int previousFps = selectedFps;
        closeCaptureDevice();
        if (gpuPipeline != null) {
            gpuPipeline.close();
            gpuPipeline = null;
        }

        try {
            selectCameraAndStart(nextCameraId, previousSize, previousFps);
            return true;
        } catch (Exception switchError) {
            String reason = switchError.getMessage() == null
                    ? "Selected camera is not compatible with Camera4." : switchError.getMessage();
            try {
                selectCameraAndStart(previousCameraId, previousSize, previousFps);
                notifyError("Camera4 could not switch cameras: " + reason
                        + " Previous camera restored.");
            } catch (Exception rollbackError) {
                notifyError("Camera4 could not switch cameras: " + reason
                        + " Previous camera could not be restored: " + rollbackError.getMessage());
            }
            return false;
        }
    }

    private void selectCameraAndStart(String requestedCameraId, Size preferredSize,
                                      int preferredFps) throws Exception {
        capabilities.selectExternalCamera(requestedCameraId);
        cameraId = capabilities.getCurrentCameraId();
        List<Size> sizes = getSupportedVideoSizes();
        if (sizes.isEmpty()) {
            throw new IllegalStateException("Selected camera has no GPU-compatible video sizes.");
        }

        selectedSize = preferredSize != null && sizes.contains(preferredSize)
                ? preferredSize : capabilities.getSelectedVideoSize();
        if (selectedSize == null || !sizes.contains(selectedSize)) selectedSize = sizes.get(0);
        List<Integer> rates = getSupportedFrameRates(selectedSize);
        selectedFps = rates.contains(preferredFps) ? preferredFps : getMaxFrameRate(selectedSize);
        if (selectedFps <= 0) {
            throw new IllegalStateException(context.getString(R.string.selected_camera_no_fps));
        }

        selectedHighSpeedRange = findHighSpeedRange(selectedSize, selectedFps);
        selectedHighSpeed = selectedHighSpeedRange != null;
        boolean accepted = selectedHighSpeed
                ? setCapabilityHighSpeedMode(selectedSize, selectedFps)
                : capabilities.setExternalVideoMode(selectedSize, selectedFps);
        if (!accepted) {
            throw new IllegalStateException(context.getString(R.string.selected_camera_no_fps));
        }

        configureGyroStabilizer();
        startGpuPipeline();
    }

    @Override public List<Size> getSupportedVideoSizes() {
        List<Size> sizes = new ArrayList<>(capabilities.getExternalCaptureSizes());
        for (Size size : capabilities.getExternalHighSpeedCaptureSizes()) {
            if (!capabilities.getExternalHighSpeedFrameRates(size).isEmpty()
                    && !sizes.contains(size)) {
                sizes.add(size);
            }
        }
        Collections.sort(sizes, new Comparator<Size>() {
            @Override public int compare(Size a, Size b) {
                long areaA = (long) a.getWidth() * a.getHeight();
                long areaB = (long) b.getWidth() * b.getHeight();
                return Long.compare(areaB, areaA);
            }
        });
        return sizes;
    }
    @Override public Size getDefaultVideoSize() {
        List<Size> sizes = getSupportedVideoSizes();
        return sizes.isEmpty() ? null : sizes.get(0);
    }
    @Override public Size findVideoSize(String value) {
        if (value == null) return null;
        for (Size size : getSupportedVideoSizes()) {
            if (CameraController.formatSize(size).equals(value)) return size;
        }
        return null;
    }
    @Override public List<Integer> getSupportedFrameRates(Size size) {
        if (size == null || !getSupportedVideoSizes().contains(size)) return Collections.emptyList();
        TreeSet<Integer> rates = new TreeSet<>(capabilities.getExternalSupportedFrameRates(size));
        for (Range<Integer> range : capabilities.getExternalHighSpeedFrameRates(size)) {
            rates.add(range.getUpper());
        }
        return new ArrayList<>(rates);
    }
    @Override public int getMaxFrameRate(Size size) {
        List<Integer> rates = getSupportedFrameRates(size);
        return rates.isEmpty() ? 0 : rates.get(rates.size() - 1);
    }

    @Override
    public boolean setVideoMode(Size size, int fps) {
        if (isRecording() || closing || size == null
                || !getSupportedVideoSizes().contains(size)
                || !getSupportedFrameRates(size).contains(fps)) return false;

        Range<Integer> highSpeedRange = findHighSpeedRange(size, fps);
        boolean nextHighSpeed = highSpeedRange != null;
        boolean sizeChanged = selectedSize == null || !selectedSize.equals(size);
        boolean modeChanged = selectedHighSpeed != nextHighSpeed
                || (nextHighSpeed && selectedFps != fps);
        boolean restart = device != null && session != null && (sizeChanged || modeChanged);
        if (restart) {
            closeCaptureDevice();
            if (gpuPipeline != null) {
                gpuPipeline.close();
                gpuPipeline = null;
            }
        }

        boolean accepted = nextHighSpeed
                ? setCapabilityHighSpeedMode(size, fps)
                : capabilities.setExternalVideoMode(size, fps);
        if (!accepted) {
            if (restart && cameraHandler != null) startGpuPipeline();
            return false;
        }

        selectedSize = size;
        selectedFps = fps;
        selectedHighSpeed = nextHighSpeed;
        selectedHighSpeedRange = highSpeedRange;
        if (sizeChanged) configureGyroStabilizer();
        if (gpuPipeline != null) gpuPipeline.setExpectedFrameRate(fps);
        if (restart && cameraHandler != null) startGpuPipeline();
        else if (!selectedHighSpeed) applyCurrentSettings();
        return true;
    }

    private Range<Integer> findHighSpeedRange(Size size, int fps) {
        for (Range<Integer> range : capabilities.getExternalHighSpeedFrameRates(size)) {
            if (range.getLower() == fps && range.getUpper() == fps) return range;
        }
        return null;
    }

    private boolean setCapabilityHighSpeedMode(Size size, int fps) {
        try {
            capabilities.setExternalHighSpeedMode(size, fps);
            return true;
        } catch (IllegalArgumentException e) {
            return false;
        }
    }

    @Override public Size getSelectedVideoSize() { return selectedSize; }
    @Override public int getSelectedFrameRate() { return selectedFps; }
    @Override public boolean isRecording() { return recording || recordingStarting; }
    @Override public boolean isCaptureSessionReady() {
        return device != null && session != null && gpuPipeline != null;
    }
    @Override public boolean supportsManualIso() { return !selectedHighSpeed && capabilities.supportsManualIso(); }
    @Override public boolean supportsManualExposure() { return !selectedHighSpeed && capabilities.supportsManualExposure(); }
    @Override public Range<Integer> isoRange() { return capabilities.isoRange(); }
    @Override public Range<Long> exposureRange() { return capabilities.exposureRange(); }
    @Override public int[] supportedAwbModes() {
        return selectedHighSpeed
                ? new int[]{CaptureRequest.CONTROL_AWB_MODE_AUTO}
                : capabilities.supportedAwbModes();
    }
    @Override public int[] supportedEffectModes() {
        return selectedHighSpeed
                ? new int[]{CaptureRequest.CONTROL_EFFECT_MODE_OFF}
                : capabilities.supportedEffectModes();
    }
    @Override public boolean supportsManualFocus() { return !selectedHighSpeed && capabilities.supportsManualFocus(); }
    @Override public float minimumFocusDistance() { return capabilities.minimumFocusDistance(); }

    private void applyCurrentSettings() {
        if (session == null || repeatingRequest == null || recording || selectedHighSpeed) return;
        try {
            capabilities.applySettingsToExternalRequest(repeatingRequest);
            session.setRepeatingRequest(repeatingRequest.build(), null, cameraHandler);
        } catch (Exception e) {
            notifyError("Camera4 settings could not be applied: " + e.getMessage());
        }
    }

    @Override public void setManualFocus(boolean enabled, float distanceDiopters) {
        if (selectedHighSpeed) return;
        capabilities.setManualFocus(enabled, distanceDiopters);
        applyCurrentSettings();
    }
    @Override public void setColorEffectMode(int mode) {
        if (selectedHighSpeed) return;
        capabilities.setColorEffectMode(mode);
        applyCurrentSettings();
    }
    @Override public void setManualIso(boolean enabled, int value) {
        if (selectedHighSpeed) return;
        capabilities.setManualIso(enabled, value);
        applyCurrentSettings();
    }
    @Override public void setManualExposure(boolean enabled, long valueNs) {
        if (selectedHighSpeed) return;
        capabilities.setManualExposure(enabled, valueNs);
        applyCurrentSettings();
    }
    @Override public void setWhiteBalanceMode(int mode) {
        if (selectedHighSpeed) return;
        capabilities.setWhiteBalanceMode(mode);
        applyCurrentSettings();
    }

    @Override
    public void onPreviewSurfaceChanged(int width, int height) {
        if (previewHolder != null) previewSurface = previewHolder.getSurface();
        if (gpuPipeline != null && isValid(previewSurface)) {
            Surface recordingSurface = recorder == null ? null : recorder.getSurface();
            gpuPipeline.setOutputSurfaces(previewSurface, recordingSurface, () -> {
                if (recording && gpuPipeline != null) {
                    gpuPipeline.setEncoderOutputEnabled(true);
                }
            });
        }
    }

    @Override
    public void captureStill() {
        if (selectedHighSpeed) {
            if (listener != null) {
                listener.onImageCaptureError(
                        "Frame grabs are unavailable during constrained high-speed capture.");
            }
            return;
        }
        if (recordingStarting) {
            notifyError(context.getString(R.string.frame_grab_busy));
            return;
        }
        capabilities.captureStillForExternalSession(device, session, repeatingRequest, recording);
    }

    @Override
    public void startRecording(boolean withAudio) {
        if (!isCaptureSessionReady() || recording || recordingStarting
                || selectedSize == null || selectedFps <= 0 || recorder != null) {
            notifyError(context.getString(R.string.camera_not_ready_recording));
            return;
        }
        if (!getSupportedVideoSizes().contains(selectedSize)
                || !getSupportedFrameRates(selectedSize).contains(selectedFps)) {
            notifyError(context.getString(R.string.video_mode_not_supported));
            return;
        }
        if (!isValid(previewSurface) || gpuPipeline == null) {
            notifyError("Camera4 GPU preview is unavailable.");
            return;
        }

        recordingStarting = true;
        try {
            createOutputTarget();
            recorder = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S
                    ? new MediaRecorder(context) : new MediaRecorder();
            if (withAudio) recorder.setAudioSource(MediaRecorder.AudioSource.MIC);
            recorder.setVideoSource(MediaRecorder.VideoSource.SURFACE);
            recorder.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4);
            if (outputDescriptor != null) recorder.setOutputFile(outputDescriptor.getFileDescriptor());
            else recorder.setOutputFile(outputFile.getAbsolutePath());
            recorder.setVideoEncoder(MediaRecorder.VideoEncoder.H264);
            if (withAudio) {
                recorder.setAudioEncoder(MediaRecorder.AudioEncoder.AAC);
                recorder.setAudioEncodingBitRate(128000);
                recorder.setAudioSamplingRate(44100);
                recorder.setAudioChannels(1);
            }
            recorder.setVideoSize(selectedSize.getWidth(), selectedSize.getHeight());
            recorder.setVideoFrameRate(selectedFps);
            recorder.setVideoEncodingBitRate(
                    capabilities.getExternalRecommendedVideoBitRate(selectedSize, selectedFps));
            recorder.setOrientationHint(capabilities.getExternalOutputOrientation());
            recorder.setOnErrorListener((mediaRecorder, what, extra) ->
                    failRecording("Camera4 encoder error " + what + " (detail " + extra + ")."));
            recorder.setOnInfoListener((mediaRecorder, what, extra) -> {
                if (what == MediaRecorder.MEDIA_RECORDER_INFO_MAX_DURATION_REACHED
                        || what == MediaRecorder.MEDIA_RECORDER_INFO_MAX_FILESIZE_REACHED) {
                    stopRecording();
                }
            });
            recorder.prepare();
            Surface encoderSurface = recorder.getSurface();
            gpuPipeline.setOutputSurfaces(previewSurface, encoderSurface, () -> {
                if (closing || !recordingStarting || recorder == null) return;
                try {
                    recorder.start();
                    recordingStarting = false;
                    recording = true;
                    gpuPipeline.setEncoderOutputEnabled(true);
                    if (listener != null) listener.onRecordingStarted();
                } catch (Exception e) {
                    failRecording("Camera4 encoder could not start: " + e.getMessage());
                }
            });
        } catch (Exception e) {
            failRecording("Camera4 recording setup failed: " + e.getMessage());
        }
    }

    private int recommendedVideoBitRate(Size size, int fps) {
        long target = (long) size.getWidth() * size.getHeight() * fps / 6L;
        return (int) Math.max(4_000_000L, Math.min(40_000_000L, target));
    }

    @Override
    public void stopRecording() {
        finalizeRecording(true, true);
    }

    private void failRecording(String message) {
        if (!recording && !recordingStarting) {
            notifyError(message);
            return;
        }
        notifyError(message);
        finalizeRecording(true, true);
    }

    private void finalizeRecording(boolean notifyListener, boolean keepPreview) {
        final boolean wasRecording = recording;
        recording = false;
        recordingStarting = false;
        final Camera4GpuFramePipeline pipeline = gpuPipeline;

        Runnable finishAfterDetach = () -> {
            boolean saved = false;
            String failure = null;
            try {
                if (recorder != null && wasRecording) {
                    recorder.stop();
                    saved = true;
                }
            } catch (Exception e) {
                saved = hasOutputData();
                failure = "Camera4 recording finalization failed: " + e.getMessage();
            }

            String location = saved ? outputLocation() : null;
            releaseRecorder();
            publishOutput(saved);
            clearOutputReferences();
            if (failure != null && listener != null) listener.onError(failure);
            if (notifyListener && listener != null) listener.onRecordingStopped(location);
            if (!keepPreview && pipeline != null) {
                pipeline.close();
                if (gpuPipeline == pipeline) gpuPipeline = null;
            }
        };

        if (pipeline != null) {
            // Stop feeding the MediaRecorder input Surface before asking its muxer to finalize.
            pipeline.setOutputSurfaces(isValid(previewSurface) ? previewSurface : null,
                    null, finishAfterDetach);
        } else {
            finishAfterDetach.run();
        }
    }

    private void createOutputTarget() throws IOException {
        String fileName = "CinemaPro_" + new SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US)
                .format(new Date()) + ".mp4";
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ContentValues values = new ContentValues();
            values.put(MediaStore.Video.Media.DISPLAY_NAME, fileName);
            values.put(MediaStore.Video.Media.MIME_TYPE, "video/mp4");
            values.put(MediaStore.Video.Media.RELATIVE_PATH,
                    Environment.DIRECTORY_MOVIES + "/CinemaPro");
            values.put(MediaStore.Video.Media.IS_PENDING, 1);
            outputUri = context.getContentResolver().insert(
                    MediaStore.Video.Media.EXTERNAL_CONTENT_URI, values);
            if (outputUri == null) throw new IOException(
                    context.getString(R.string.media_store_video_create_failed));
            outputDescriptor = context.getContentResolver().openFileDescriptor(outputUri, "w");
            if (outputDescriptor == null) throw new IOException(
                    context.getString(R.string.media_store_video_open_failed));
        } else {
            File base = context.getExternalFilesDir(Environment.DIRECTORY_MOVIES);
            File directory = new File(base, "CinemaPro");
            if (!directory.exists() && !directory.mkdirs()) {
                throw new IOException(context.getString(R.string.camera_movies_dir_failed));
            }
            outputFile = new File(directory, fileName);
        }
    }

    private boolean hasOutputData() {
        try {
            if (outputFile != null) return outputFile.exists() && outputFile.length() > 0L;
            return outputDescriptor != null && outputDescriptor.getStatSize() > 0L;
        } catch (Exception ignored) {
            return false;
        }
    }

    private String outputLocation() {
        if (outputUri != null) return outputUri.toString();
        return outputFile == null ? null : outputFile.getAbsolutePath();
    }

    private void publishOutput(boolean success) {
        if (outputUri != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            if (success) {
                ContentValues values = new ContentValues();
                values.put(MediaStore.Video.Media.IS_PENDING, 0);
                context.getContentResolver().update(outputUri, values, null, null);
            } else {
                context.getContentResolver().delete(outputUri, null, null);
            }
        } else if (outputFile != null) {
            if (success) {
                android.media.MediaScannerConnection.scanFile(context,
                        new String[]{outputFile.getAbsolutePath()},
                        new String[]{"video/mp4"}, null);
            } else {
                //noinspection ResultOfMethodCallIgnored
                outputFile.delete();
            }
        }
    }

    private void releaseRecorder() {
        if (recorder != null) {
            try { recorder.reset(); } catch (Exception ignored) { }
            try { recorder.release(); } catch (Exception ignored) { }
            recorder = null;
        }
        if (outputDescriptor != null) {
            try { outputDescriptor.close(); } catch (IOException ignored) { }
            outputDescriptor = null;
        }
    }

    private void clearOutputReferences() {
        outputUri = null;
        outputFile = null;
    }

    private static boolean isValid(Surface surface) {
        return surface != null && surface.isValid();
    }
}
