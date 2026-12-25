package com.cinemapro.camera;

import android.Manifest;
import android.content.ContentValues;
import android.content.Context;
import android.content.pm.PackageManager;
import android.hardware.camera2.CameraAccessException;
import android.hardware.camera2.CameraCaptureSession;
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
import android.view.Surface;
import android.view.SurfaceHolder;
import android.view.WindowManager;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Date;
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

    private Listener listener;
    private SurfaceHolder previewHolder;
    private Surface previewSurface;
    private Surface cameraInputSurface;
    private CameraDevice device;
    private CameraCaptureSession session;
    private CaptureRequest.Builder repeatingRequest;
    private Camera4GpuFramePipeline gpuPipeline;
    private HandlerThread cameraThread;
    private Handler cameraHandler;

    private String cameraId;
    private Size selectedSize;
    private int selectedFps;
    private boolean closing;
    private boolean awaitingDeviceClose;
    private boolean pendingCameraOpen;
    private boolean recording;
    private boolean recordingStarting;

    private MediaRecorder recorder;
    private ParcelFileDescriptor outputDescriptor;
    private Uri outputUri;
    private File outputFile;

    public Camera4Backend(Context context) {
        this.context = context.getApplicationContext();
        this.cameraManager = (CameraManager) this.context.getSystemService(Context.CAMERA_SERVICE);
        this.capabilities = new CameraController(this.context);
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
            List<Size> sizes = capabilities.getExternalCaptureSizes();
            if (sizes.isEmpty()) {
                throw new IllegalStateException(
                        "No video size is supported by both SurfaceTexture and the AVC encoder.");
            }
            Size initial = capabilities.getDefaultVideoSize();
            if (initial == null || !sizes.contains(initial)) initial = sizes.get(0);
            int fps = capabilities.getSupportedFrameRates(initial).isEmpty()
                    ? 0 : capabilities.getMaxFrameRate(initial);
            if (fps <= 0 || !capabilities.setVideoMode(initial, fps)) {
                throw new IllegalStateException(context.getString(R.string.selected_camera_no_fps));
            }
            selectedSize = initial;
            selectedFps = fps;

            cameraThread = new HandlerThread("CinemaProCamera4Capture");
            cameraThread.start();
            cameraHandler = new Handler(cameraThread.getLooper());
            startGpuPipeline();
        } catch (Exception e) {
            notifyError(context.getString(R.string.camera_unavailable_format, e.getMessage()));
        }
    }

    private void startGpuPipeline() {
        if (closing || !isValid(previewSurface) || selectedSize == null) {
            notifyError("Camera4 cannot start because its preview or video mode is unavailable.");
            return;
        }
        if (gpuPipeline != null) gpuPipeline.close();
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
                // Statistics are intentionally exposed by the pipeline for diagnostics.
                // The production UI will consume them in a later Camera4 status panel.
            }

            @Override public void onError(String message) {
                if (!closing) {
                    notifyError(message);
                    if (recording || recordingStarting) failRecording(message);
                }
            }
        });
    }

    private void openSelectedCamera() {
        if (closing || cameraHandler == null || !isValid(cameraInputSurface)) return;
        if (awaitingDeviceClose) {
            pendingCameraOpen = true;
            return;
        }
        try {
            cameraManager.openCamera(cameraId, new CameraDevice.StateCallback() {
                @Override public void onOpened(CameraDevice camera) {
                    if (closing || !cameraId.equals(camera.getId())) {
                        camera.close();
                        return;
                    }
                    device = camera;
                    createPreviewSession();
                }

                @Override public void onDisconnected(CameraDevice camera) {
                    camera.close();
                    if (device == camera) device = null;
                    if (!closing) notifyError(context.getString(R.string.camera_disconnected));
                }

                @Override public void onError(CameraDevice camera, int error) {
                    camera.close();
                    if (device == camera) device = null;
                    if (!closing) notifyError(context.getString(R.string.camera2_error_format, error));
                }

                @Override public void onClosed(CameraDevice camera) {
                    if (awaitingDeviceClose) {
                        awaitingDeviceClose = false;
                        if (pendingCameraOpen && !closing) {
                            pendingCameraOpen = false;
                            openSelectedCamera();
                        }
                    }
                }
            }, cameraHandler);
        } catch (Exception e) {
            notifyError(context.getString(R.string.camera_unavailable_format, e.getMessage()));
        }
    }

    private void createPreviewSession() {
        if (closing || device == null || !isValid(cameraInputSurface)) return;
        try {
            List<Surface> outputs = new ArrayList<>();
            outputs.add(cameraInputSurface);
            Surface stillSurface = capabilities.getExternalStillCaptureSurface();
            if (isValid(stillSurface)) outputs.add(stillSurface);

            CameraDevice sessionDevice = device;
            CaptureRequest.Builder request = sessionDevice.createCaptureRequest(
                    CameraDevice.TEMPLATE_RECORD);
            request.addTarget(cameraInputSurface);
            capabilities.applySettingsToExternalRequest(request);

            sessionDevice.createCaptureSession(outputs, new CameraCaptureSession.StateCallback() {
                @Override public void onConfigured(CameraCaptureSession configured) {
                    if (closing || device != sessionDevice) {
                        configured.close();
                        return;
                    }
                    session = configured;
                    repeatingRequest = request;
                    try {
                        configured.setRepeatingRequest(request.build(), null, cameraHandler);
                        notifyReady();
                    } catch (CameraAccessException | IllegalStateException e) {
                        configured.close();
                        session = null;
                        repeatingRequest = null;
                        notifyError("Camera4 could not start its GPU preview: " + e.getMessage());
                    }
                }

                @Override public void onConfigureFailed(CameraCaptureSession failed) {
                    failed.close();
                    if (!closing && device == sessionDevice) {
                        session = null;
                        repeatingRequest = null;
                        notifyError("Camera4 camera session configuration failed.");
                    }
                }
            }, cameraHandler);
        } catch (Exception e) {
            notifyError("Camera4 preview setup failed: " + e.getMessage());
        }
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
        capabilities.closeExternalCaptureResources();
        if (cameraThread != null) {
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
        try {
            closeCaptureDevice();
            if (gpuPipeline != null) {
                gpuPipeline.close();
                gpuPipeline = null;
            }
            capabilities.selectExternalCamera(nextCameraId);
            cameraId = capabilities.getCurrentCameraId();
            List<Size> sizes = capabilities.getExternalCaptureSizes();
            if (sizes.isEmpty()) throw new IllegalStateException("Selected camera has no GPU-compatible video sizes.");
            selectedSize = capabilities.getSelectedVideoSize();
            if (selectedSize == null || !sizes.contains(selectedSize)) selectedSize = sizes.get(0);
            List<Integer> rates = capabilities.getSupportedFrameRates(selectedSize);
            selectedFps = rates.contains(selectedFps) ? selectedFps
                    : capabilities.getMaxFrameRate(selectedSize);
            if (selectedFps <= 0 || !capabilities.setVideoMode(selectedSize, selectedFps)) {
                throw new IllegalStateException(context.getString(R.string.selected_camera_no_fps));
            }
            startGpuPipeline();
            return true;
        } catch (Exception e) {
            notifyError("Camera4 could not switch cameras: " + e.getMessage());
            return false;
        }
    }

    @Override public List<Size> getSupportedVideoSizes() {
        return capabilities.getExternalCaptureSizes();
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
        return capabilities.getSupportedFrameRates(size);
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

        boolean restart = device != null && session != null
                && (selectedSize == null || !selectedSize.equals(size));
        if (restart) {
            closeCaptureDevice();
            if (gpuPipeline != null) {
                gpuPipeline.close();
                gpuPipeline = null;
            }
        }
        if (!capabilities.setVideoMode(size, fps)) {
            if (restart && cameraHandler != null) startGpuPipeline();
            return false;
        }
        selectedSize = size;
        selectedFps = fps;
        if (restart && cameraHandler != null) startGpuPipeline();
        else applyCurrentSettings();
        return true;
    }

    @Override public Size getSelectedVideoSize() { return selectedSize; }
    @Override public int getSelectedFrameRate() { return selectedFps; }
    @Override public boolean isRecording() { return recording || recordingStarting; }
    @Override public boolean isCaptureSessionReady() {
        return device != null && session != null && gpuPipeline != null;
    }
    @Override public boolean supportsManualIso() { return capabilities.supportsManualIso(); }
    @Override public boolean supportsManualExposure() { return capabilities.supportsManualExposure(); }
    @Override public Range<Integer> isoRange() { return capabilities.isoRange(); }
    @Override public Range<Long> exposureRange() { return capabilities.exposureRange(); }
    @Override public int[] supportedAwbModes() { return capabilities.supportedAwbModes(); }
    @Override public int[] supportedEffectModes() { return capabilities.supportedEffectModes(); }
    @Override public boolean supportsManualFocus() { return capabilities.supportsManualFocus(); }
    @Override public float minimumFocusDistance() { return capabilities.minimumFocusDistance(); }

    private void applyCurrentSettings() {
        if (session == null || repeatingRequest == null || recording) return;
        try {
            capabilities.applySettingsToExternalRequest(repeatingRequest);
            session.setRepeatingRequest(repeatingRequest.build(), null, cameraHandler);
        } catch (Exception e) {
            notifyError("Camera4 settings could not be applied: " + e.getMessage());
        }
    }

    @Override public void setManualFocus(boolean enabled, float distanceDiopters) {
        capabilities.setManualFocus(enabled, distanceDiopters);
        applyCurrentSettings();
    }
    @Override public void setColorEffectMode(int mode) {
        capabilities.setColorEffectMode(mode);
        applyCurrentSettings();
    }
    @Override public void setManualIso(boolean enabled, int value) {
        capabilities.setManualIso(enabled, value);
        applyCurrentSettings();
    }
    @Override public void setManualExposure(boolean enabled, long valueNs) {
        capabilities.setManualExposure(enabled, valueNs);
        applyCurrentSettings();
    }
    @Override public void setWhiteBalanceMode(int mode) {
        capabilities.setWhiteBalanceMode(mode);
        applyCurrentSettings();
    }

    @Override
    public void onPreviewSurfaceChanged(int width, int height) {
        if (previewHolder != null) previewSurface = previewHolder.getSurface();
        if (gpuPipeline != null && isValid(previewSurface)) {
            Surface recordingSurface = recorder == null ? null : recorder.getSurface();
            gpuPipeline.setOutputSurfaces(previewSurface, recordingSurface);
        }
    }

    @Override
    public void captureStill() {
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
            recorder.setVideoEncodingBitRate(recommendedVideoBitRate(selectedSize, selectedFps));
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
