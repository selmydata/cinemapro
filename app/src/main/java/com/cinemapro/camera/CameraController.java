package com.cinemapro.camera;

import android.Manifest;
import android.content.ContentValues;
import android.content.Context;
import android.content.pm.PackageManager;
import android.hardware.camera2.CameraAccessException;
import android.hardware.camera2.CameraCaptureSession;
import android.hardware.camera2.CameraCharacteristics;
import android.hardware.camera2.CameraDevice;
import android.hardware.camera2.CameraManager;
import android.hardware.camera2.CaptureRequest;
import android.hardware.camera2.params.StreamConfigurationMap;
import android.media.MediaRecorder;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.os.ParcelFileDescriptor;
import android.provider.MediaStore;
import android.util.Range;
import android.util.Size;
import android.view.Surface;
import android.view.WindowManager;

import java.io.File;
import java.io.IOException;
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
public final class CameraController {
    public interface Listener {
        void onReady();
        void onError(String message);
        void onRecordingStarted();
        void onRecordingStopped(String savedLocation);
    }

    private final Context context;
    private final CameraManager manager;
    private CameraDevice device;
    private CameraCaptureSession session;
    private CaptureRequest.Builder request;
    private CameraCharacteristics characteristics;
    private StreamConfigurationMap streamMap;
    private String cameraId;
    private Surface previewSurface;
    private Listener listener;

    private Size selectedSize;
    private int selectedFps = 30;
    private Range<Integer> selectedFpsRange;
    private int iso = 400;
    private long exposureNs = 1_000_000_000L / 48;
    private boolean manualIso;
    private boolean manualExposure;
    private int whiteBalanceMode = CaptureRequest.CONTROL_AWB_MODE_AUTO;

    private MediaRecorder recorder;
    private ParcelFileDescriptor outputDescriptor;
    private Uri outputUri;
    private File outputFile;
    private boolean recording;
    private boolean recordingStarting;

    public CameraController(Context context) {
        this.context = context.getApplicationContext();
        manager = (CameraManager) this.context.getSystemService(Context.CAMERA_SERVICE);
    }

    public void open(Surface surface, Listener callback) {
        previewSurface = surface;
        listener = callback;
        if (context.checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
            callback.onError("Camera permission is missing");
            return;
        }
        try {
            cameraId = findBackCamera();
            characteristics = manager.getCameraCharacteristics(cameraId);
            streamMap = characteristics.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP);
            selectedSize = getDefaultVideoSize();
            if (selectedSize != null) {
                selectedFps = getMaxFrameRate(selectedSize);
                selectedFpsRange = findFrameRateRange(selectedSize, selectedFps);
            }
            manager.openCamera(cameraId, new CameraDevice.StateCallback() {
                @Override public void onOpened(CameraDevice camera) {
                    device = camera;
                    startPreview();
                }
                @Override public void onDisconnected(CameraDevice camera) {
                    camera.close();
                    device = null;
                    notifyError("Camera disconnected");
                }
                @Override public void onError(CameraDevice camera, int error) {
                    camera.close();
                    device = null;
                    notifyError("Camera2 error: " + error);
                }
            }, null);
        } catch (Exception e) {
            callback.onError("Camera unavailable: " + e.getMessage());
        }
    }

    private String findBackCamera() throws CameraAccessException {
        for (String id : manager.getCameraIdList()) {
            CameraCharacteristics c = manager.getCameraCharacteristics(id);
            Integer facing = c.get(CameraCharacteristics.LENS_FACING);
            if (facing != null && facing == CameraCharacteristics.LENS_FACING_BACK) return id;
        }
        String[] ids = manager.getCameraIdList();
        if (ids.length == 0) throw new IllegalStateException("No cameras found");
        return ids[0];
    }

    public List<Size> getSupportedVideoSizes() {
        if (streamMap == null) return Collections.emptyList();
        Size[] sizes = streamMap.getOutputSizes(MediaRecorder.class);
        if (sizes == null || sizes.length == 0) return Collections.emptyList();
        List<Size> result = new ArrayList<>(Arrays.asList(sizes));
        Collections.sort(result, new Comparator<Size>() {
            @Override public int compare(Size a, Size b) {
                long areaA = (long) a.getWidth() * a.getHeight();
                long areaB = (long) b.getWidth() * b.getHeight();
                return Long.compare(areaB, areaA);
            }
        });
        return result;
    }

    public Size getDefaultVideoSize() {
        List<Size> sizes = getSupportedVideoSizes();
        return sizes.isEmpty() ? null : sizes.get(0);
    }

    public Size findVideoSize(String value) {
        if (value == null) return null;
        for (Size size : getSupportedVideoSizes()) {
            if (formatSize(size).equals(value)) return size;
        }
        return null;
    }

    public static String formatSize(Size size) {
        return size.getWidth() + "×" + size.getHeight();
    }

    public List<Integer> getSupportedFrameRates(Size size) {
        if (characteristics == null || streamMap == null || size == null) return Collections.emptyList();
        Range<Integer>[] ranges = characteristics.get(CameraCharacteristics.CONTROL_AE_AVAILABLE_TARGET_FPS_RANGES);
        if (ranges == null || ranges.length == 0) return Collections.emptyList();

        long minDurationNs = 0L;
        try {
            minDurationNs = streamMap.getOutputMinFrameDuration(MediaRecorder.class, size);
        } catch (IllegalArgumentException ignored) {
            // Some HALs omit duration metadata for an otherwise advertised output size.
        }
        int durationLimit = minDurationNs > 0L ? (int) Math.max(1L, 1_000_000_000L / minDurationNs) : Integer.MAX_VALUE;

        int[] commonRates = new int[]{15, 24, 25, 30, 48, 50, 60, 90, 120};
        TreeSet<Integer> result = new TreeSet<>();
        for (Range<Integer> range : ranges) {
            for (int rate : commonRates) {
                if (range.contains(rate) && rate <= durationLimit) result.add(rate);
            }
            int upper = Math.min(range.getUpper(), durationLimit);
            if (upper >= range.getLower() && upper > 0) result.add(upper);
        }
        return new ArrayList<>(result);
    }

    public int getMaxFrameRate(Size size) {
        List<Integer> rates = getSupportedFrameRates(size);
        if (rates.isEmpty()) return 0;
        return rates.get(rates.size() - 1);
    }

    private Range<Integer> findFrameRateRange(Size size, int fps) {
        if (characteristics == null || fps <= 0) return null;
        Range<Integer>[] ranges = characteristics.get(CameraCharacteristics.CONTROL_AE_AVAILABLE_TARGET_FPS_RANGES);
        if (ranges == null) return null;
        long minDurationNs = 0L;
        try {
            minDurationNs = streamMap.getOutputMinFrameDuration(MediaRecorder.class, size);
        } catch (Exception ignored) { }
        int durationLimit = minDurationNs > 0L ? (int) Math.max(1L, 1_000_000_000L / minDurationNs) : Integer.MAX_VALUE;
        if (fps > durationLimit) return null;

        Range<Integer> best = null;
        int bestSpan = Integer.MAX_VALUE;
        for (Range<Integer> range : ranges) {
            if (range.contains(fps)) {
                int span = range.getUpper() - range.getLower();
                if (best == null || span < bestSpan) {
                    best = range;
                    bestSpan = span;
                }
            }
        }
        return best;
    }

    public boolean setVideoMode(Size size, int fps) {
        if (size == null || !getSupportedVideoSizes().contains(size)) return false;
        Range<Integer> range = findFrameRateRange(size, fps);
        if (range == null) return false;
        selectedSize = size;
        selectedFps = fps;
        selectedFpsRange = range;
        applyCurrentRequest();
        return true;
    }

    public Size getSelectedVideoSize() { return selectedSize; }
    public int getSelectedFrameRate() { return selectedFps; }
    public boolean isRecording() { return recording || recordingStarting; }

    public boolean supportsManualIso() {
        return characteristics != null && characteristics.get(CameraCharacteristics.SENSOR_INFO_SENSITIVITY_RANGE) != null;
    }
    public boolean supportsManualExposure() {
        return characteristics != null && characteristics.get(CameraCharacteristics.SENSOR_INFO_EXPOSURE_TIME_RANGE) != null;
    }
    public Range<Integer> isoRange() {
        return characteristics == null ? null : characteristics.get(CameraCharacteristics.SENSOR_INFO_SENSITIVITY_RANGE);
    }
    public Range<Long> exposureRange() {
        return characteristics == null ? null : characteristics.get(CameraCharacteristics.SENSOR_INFO_EXPOSURE_TIME_RANGE);
    }
    public int[] supportedAwbModes() {
        int[] modes = characteristics == null ? null : characteristics.get(CameraCharacteristics.CONTROL_AWB_AVAILABLE_MODES);
        return modes == null ? new int[0] : modes;
    }

    public void setManualIso(boolean enabled, int value) {
        manualIso = enabled;
        iso = value;
        applyCurrentRequest();
    }
    public void setManualExposure(boolean enabled, long valueNs) {
        manualExposure = enabled;
        exposureNs = valueNs;
        applyCurrentRequest();
    }
    public void setWhiteBalanceMode(int mode) {
        whiteBalanceMode = mode;
        applyCurrentRequest();
    }

    private void startPreview() {
        if (device == null || previewSurface == null || !previewSurface.isValid()) return;
        try {
            CaptureRequest.Builder previewRequest = device.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW);
            previewRequest.addTarget(previewSurface);
            applySettings(previewRequest);
            device.createCaptureSession(Collections.singletonList(previewSurface), new CameraCaptureSession.StateCallback() {
                @Override public void onConfigured(CameraCaptureSession configured) {
                    if (device == null) {
                        configured.close();
                        return;
                    }
                    session = configured;
                    request = previewRequest;
                    applyCurrentRequest();
                    if (listener != null) listener.onReady();
                }
                @Override public void onConfigureFailed(CameraCaptureSession failed) {
                    notifyError("Camera preview configuration failed");
                }
            }, null);
        } catch (Exception e) {
            notifyError("Could not start preview: " + e.getMessage());
        }
    }

    private void applySettings(CaptureRequest.Builder builder) {
        builder.set(CaptureRequest.CONTROL_MODE, CaptureRequest.CONTROL_MODE_AUTO);
        builder.set(CaptureRequest.CONTROL_AWB_MODE, whiteBalanceMode);

        int[] afModes = characteristics == null ? null : characteristics.get(CameraCharacteristics.CONTROL_AF_AVAILABLE_MODES);
        if (afModes != null) {
            for (int mode : afModes) {
                if (mode == CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_VIDEO) {
                    builder.set(CaptureRequest.CONTROL_AF_MODE, mode);
                    break;
                }
            }
        }

        boolean manual = manualIso || manualExposure;
        builder.set(CaptureRequest.CONTROL_AE_MODE, manual ? CaptureRequest.CONTROL_AE_MODE_OFF : CaptureRequest.CONTROL_AE_MODE_ON);
        if (manual && supportsManualIso()) {
            Range<Integer> range = isoRange();
            builder.set(CaptureRequest.SENSOR_SENSITIVITY, clamp(iso, range));
        }
        if (manual && supportsManualExposure()) {
            Range<Long> range = exposureRange();
            builder.set(CaptureRequest.SENSOR_EXPOSURE_TIME, clamp(exposureNs, range));
        }
        if (selectedFpsRange != null) {
            builder.set(CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE, selectedFpsRange);
        }
    }

    private static int clamp(int value, Range<Integer> range) {
        return Math.max(range.getLower(), Math.min(range.getUpper(), value));
    }
    private static long clamp(long value, Range<Long> range) {
        return Math.max(range.getLower(), Math.min(range.getUpper(), value));
    }

    private void applyCurrentRequest() {
        if (session == null || request == null) return;
        try {
            applySettings(request);
            session.setRepeatingRequest(request.build(), null, null);
        } catch (Exception e) {
            notifyError("Camera rejected settings: " + e.getMessage());
        }
    }

    public void startRecording() {
        if (device == null || recording || recordingStarting || selectedSize == null || selectedFpsRange == null) {
            notifyError("Camera is not ready for recording");
            return;
        }
        recordingStarting = true;
        try {
            createOutputTarget();
            recorder = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S
                    ? new MediaRecorder(context) : new MediaRecorder();
            boolean withAudio = context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED;

            if (withAudio) recorder.setAudioSource(MediaRecorder.AudioSource.MIC);
            recorder.setVideoSource(MediaRecorder.VideoSource.SURFACE);
            recorder.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4);
            if (outputDescriptor != null) {
                recorder.setOutputFile(outputDescriptor.getFileDescriptor());
            } else {
                recorder.setOutputFile(outputFile.getAbsolutePath());
            }
            recorder.setVideoEncoder(MediaRecorder.VideoEncoder.H264);
            if (withAudio) {
                recorder.setAudioEncoder(MediaRecorder.AudioEncoder.AAC);
                recorder.setAudioEncodingBitRate(128000);
                recorder.setAudioSamplingRate(44100);
            }
            recorder.setVideoSize(selectedSize.getWidth(), selectedSize.getHeight());
            recorder.setVideoFrameRate(selectedFps);
            long pixelsPerSecond = (long) selectedSize.getWidth() * selectedSize.getHeight() * selectedFps;
            int bitRate = (int) Math.max(8_000_000L, Math.min(60_000_000L, pixelsPerSecond / 6L));
            recorder.setVideoEncodingBitRate(bitRate);
            recorder.setOrientationHint(getOutputOrientation());
            recorder.prepare();

            Surface recorderSurface = recorder.getSurface();
            if (session != null) {
                try { session.stopRepeating(); } catch (Exception ignored) { }
                session.close();
                session = null;
                request = null;
            }

            device.createCaptureSession(Arrays.asList(previewSurface, recorderSurface), new CameraCaptureSession.StateCallback() {
                @Override public void onConfigured(CameraCaptureSession configured) {
                    if (device == null || recorder == null) {
                        configured.close();
                        return;
                    }
                    try {
                        session = configured;
                        CaptureRequest.Builder recordRequest = device.createCaptureRequest(CameraDevice.TEMPLATE_RECORD);
                        recordRequest.addTarget(previewSurface);
                        recordRequest.addTarget(recorderSurface);
                        request = recordRequest;
                        applySettings(recordRequest);
                        session.setRepeatingRequest(recordRequest.build(), null, null);
                        recorder.start();
                        recordingStarting = false;
                        recording = true;
                        if (listener != null) listener.onRecordingStarted();
                    } catch (Exception e) {
                        failRecording("Could not start recording: " + e.getMessage());
                    }
                }
                @Override public void onConfigureFailed(CameraCaptureSession failed) {
                    failRecording("Camera could not configure the recording session");
                }
            }, null);
        } catch (Exception e) {
            failRecording("Recording setup failed: " + e.getMessage());
        }
    }

    public void stopRecording() {
        if (!recording && !recordingStarting) return;
        boolean saved = false;
        try {
            if (session != null) {
                try { session.stopRepeating(); } catch (Exception ignored) { }
                try { session.abortCaptures(); } catch (Exception ignored) { }
            }
            if (recorder != null && recording) {
                recorder.stop();
                saved = true;
            }
        } catch (Exception e) {
            notifyError("Recording was too short or could not be finalized");
        }
        releaseRecorder();
        publishOutput(saved);
        recording = false;
        recordingStarting = false;
        if (session != null) {
            session.close();
            session = null;
        }
        request = null;
        if (listener != null) listener.onRecordingStopped(saved ? outputLocation() : null);
        clearOutputReferences();
        startPreview();
    }

    private void failRecording(String message) {
        releaseRecorder();
        publishOutput(false);
        recording = false;
        recordingStarting = false;
        clearOutputReferences();
        if (listener != null) listener.onError(message);
        if (session != null) {
            session.close();
            session = null;
        }
        request = null;
        startPreview();
    }

    private void createOutputTarget() throws IOException {
        String fileName = "CinemaPro_" + new SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(new Date()) + ".mp4";
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ContentValues values = new ContentValues();
            values.put(MediaStore.Video.Media.DISPLAY_NAME, fileName);
            values.put(MediaStore.Video.Media.MIME_TYPE, "video/mp4");
            values.put(MediaStore.Video.Media.RELATIVE_PATH, Environment.DIRECTORY_MOVIES + "/CinemaPro");
            values.put(MediaStore.Video.Media.IS_PENDING, 1);
            outputUri = context.getContentResolver().insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, values);
            if (outputUri == null) throw new IOException("Could not create video in MediaStore");
            outputDescriptor = context.getContentResolver().openFileDescriptor(outputUri, "w");
            if (outputDescriptor == null) throw new IOException("Could not open video output");
        } else {
            File directory = new File(context.getExternalFilesDir(Environment.DIRECTORY_MOVIES), "CinemaPro");
            if (!directory.exists() && !directory.mkdirs()) throw new IOException("Could not create Movies directory");
            outputFile = new File(directory, fileName);
        }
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
                        new String[]{outputFile.getAbsolutePath()}, new String[]{"video/mp4"}, null);
            } else {
                //noinspection ResultOfMethodCallIgnored
                outputFile.delete();
            }
        }
    }

    private String outputLocation() {
        if (outputUri != null) return outputUri.toString();
        return outputFile == null ? null : outputFile.getAbsolutePath();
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
        return (((sensor == null ? 0 : sensor) - rotation) + 360) % 360;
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

    public void close() {
        if (recording || recordingStarting) stopRecording();
        if (session != null) {
            session.close();
            session = null;
        }
        if (device != null) {
            device.close();
            device = null;
        }
        request = null;
    }

    private void notifyError(String message) {
        if (listener != null) listener.onError(message);
    }
}
