package com.cinemapro.camera;

import android.Manifest;
import android.content.ContentValues;
import android.content.Context;
import android.content.pm.PackageManager;
import android.graphics.ImageFormat;
import android.graphics.Rect;
import android.graphics.SurfaceTexture;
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
public final class CameraController implements CameraBackend {

    private final Context context;
    private final CameraManager manager;
    private CameraDevice device;
    private boolean openingDevice;
    private Runnable pendingCloseCallback;
    private CameraCaptureSession session;
    private CaptureRequest.Builder request;
    private CameraCharacteristics characteristics;
    private StreamConfigurationMap streamMap;
    private List<MediaCodecInfo.VideoCapabilities> avcEncoderCapabilities = Collections.emptyList();
    private String cameraId;
    private Surface previewSurface;
    private SurfaceHolder previewHolder;
    private CameraBackend.Listener listener;
    private boolean closing;
    private Size requestedPreviewBufferSize;
    private boolean previewBufferReady;
    private CameraState rollbackCameraState;
    private boolean switchingCamera;
    private ImageReader imageReader;
    private HandlerThread imageThread;
    private Handler imageHandler;
    private Uri imageOutputUri;
    private File imageOutputFile;
    private boolean imageCaptureInFlight;

    private Size selectedSize;
    private int selectedFps = 30;
    private Range<Integer> selectedFpsRange;
    private int iso = 400;
    private long exposureNs = 1_000_000_000L / 48;
    private boolean manualIso;
    private boolean manualExposure;
    private int whiteBalanceMode = CaptureRequest.CONTROL_AWB_MODE_AUTO;
    private long maxFrameDurationNs;
    private boolean manualFocus;
    private float focusDistance;
    private int colorEffectMode = CaptureRequest.CONTROL_EFFECT_MODE_OFF;

    private MediaRecorder recorder;
    private ParcelFileDescriptor outputDescriptor;
    private Uri outputUri;
    private File outputFile;
    private boolean recording;
    private boolean recordingStarting;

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

    /**
     * Initializes capability and setting state for a separate Camera4-owned camera session.
     * This does not open a CameraDevice or create a CameraCaptureSession.
     */
    void initializeForExternalCapture(SurfaceHolder holder, String preferredCameraId,
                                      CameraBackend.Listener callback) throws Exception {
        closeExternalCaptureResources();
        previewHolder = holder;
        previewSurface = holder == null ? null : holder.getSurface();
        listener = callback;
        closing = false;
        List<String> availableIds = getAvailableLensIds();
        cameraId = preferredCameraId != null && availableIds.contains(preferredCameraId)
                ? preferredCameraId : findBackCamera();
        loadExternalCameraCharacteristics(cameraId);
        List<Size> externalSizes = getExternalCaptureSizes();
        if (!externalSizes.isEmpty()) {
            selectedSize = externalSizes.get(0);
            selectedFps = getExternalMaxFrameRate(selectedSize);
            if (!setExternalVideoMode(selectedSize, selectedFps)) {
                throw new IllegalStateException(context.getString(R.string.selected_camera_no_fps));
            }
        } else {
            List<Size> highSpeedSizes = getExternalHighSpeedCaptureSizes();
            if (highSpeedSizes.isEmpty()) {
                throw new IllegalStateException(
                        "Camera has no SurfaceTexture output compatible with an AVC encoder.");
            }
            selectedSize = highSpeedSizes.get(0);
            List<Range<Integer>> highSpeedRates = getExternalHighSpeedFrameRates(selectedSize);
            if (highSpeedRates.isEmpty()) {
                throw new IllegalStateException(context.getString(R.string.selected_camera_no_fps));
            }
            selectedFps = highSpeedRates.get(highSpeedRates.size() - 1).getUpper();
            setExternalHighSpeedMode(selectedSize, selectedFps);
        }

        imageThread = new HandlerThread("CinemaProCamera4StillCapture");
        imageThread.start();
        imageHandler = new Handler(imageThread.getLooper());
        if (selectedFpsRange != null) createImageReader(selectedSize);
    }

    private void loadExternalCameraCharacteristics(String id) throws CameraAccessException {
        cameraId = id;
        characteristics = manager.getCameraCharacteristics(id);
        streamMap = characteristics.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP);
        if (streamMap == null) {
            throw new IllegalStateException(context.getString(R.string.selected_camera_no_video));
        }
        Long duration = characteristics.get(CameraCharacteristics.SENSOR_INFO_MAX_FRAME_DURATION);
        maxFrameDurationNs = duration == null ? 0L : duration;
        avcEncoderCapabilities = discoverAvcEncoderCapabilities();
    }

    void selectExternalCamera(String id) throws Exception {
        if (id == null || !getAvailableLensIds().contains(id)) {
            throw new IllegalArgumentException(context.getString(R.string.selected_camera_no_video));
        }
        Size previousSize = selectedSize;
        int previousFps = selectedFps;
        loadExternalCameraCharacteristics(id);
        // A camera-specific ImageReader cannot be reused after switching lenses, even when
        // the two cameras expose an identically sized JPEG stream.
        if (imageReader != null) {
            imageReader.close();
            imageReader = null;
        }
        List<Size> sizes = getExternalCaptureSizes();
        Size nextSize = previousSize != null && sizes.contains(previousSize)
                ? previousSize : (sizes.isEmpty() ? null : sizes.get(0));
        if (nextSize != null) {
            List<Integer> rates = getExternalSupportedFrameRates(nextSize);
            int nextFps = rates.contains(previousFps) ? previousFps : getExternalMaxFrameRate(nextSize);
            if (!setExternalVideoMode(nextSize, nextFps)) {
                throw new IllegalStateException(context.getString(R.string.selected_camera_no_fps));
            }
            return;
        }

        List<Size> highSpeedSizes = getExternalHighSpeedCaptureSizes();
        nextSize = previousSize != null && highSpeedSizes.contains(previousSize)
                ? previousSize : (highSpeedSizes.isEmpty() ? null : highSpeedSizes.get(0));
        if (nextSize == null || !configurePreviewBufferSize(nextSize)) {
            throw new IllegalStateException(context.getString(R.string.selected_camera_no_video_modes));
        }
        List<Range<Integer>> highSpeedRates = getExternalHighSpeedFrameRates(nextSize);
        if (highSpeedRates.isEmpty()) {
            throw new IllegalStateException(context.getString(R.string.selected_camera_no_fps));
        }
        int nextFps = highSpeedRates.get(highSpeedRates.size() - 1).getUpper();
        setExternalHighSpeedMode(nextSize, nextFps);
    }

    List<Size> getExternalCaptureSizes() {
        if (streamMap == null) return Collections.emptyList();
        Size[] textureSizes = streamMap.getOutputSizes(SurfaceTexture.class);
        if (textureSizes == null || textureSizes.length == 0) return Collections.emptyList();
        List<Size> result = new ArrayList<>();
        for (Size size : textureSizes) {
            if (encoderSupportsSize(size) && !getExternalSupportedFrameRates(size).isEmpty()) {
                result.add(size);
            }
        }
        Collections.sort(result, new Comparator<Size>() {
            @Override public int compare(Size a, Size b) {
                long areaA = (long) a.getWidth() * a.getHeight();
                long areaB = (long) b.getWidth() * b.getHeight();
                return Long.compare(areaB, areaA);
            }
        });
        return result;
    }

    List<Size> getExternalHighSpeedCaptureSizes() {
        if (streamMap == null || characteristics == null) return Collections.emptyList();
        int[] capabilities = characteristics.get(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES);
        boolean supported = false;
        if (capabilities != null) {
            for (int value : capabilities) {
                if (value == CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES_CONSTRAINED_HIGH_SPEED_VIDEO) {
                    supported = true;
                    break;
                }
            }
        }
        if (!supported) return Collections.emptyList();

        Size[] highSpeedSizes = streamMap.getHighSpeedVideoSizes();
        Size[] textureSizes = streamMap.getOutputSizes(SurfaceTexture.class);
        if (highSpeedSizes == null || highSpeedSizes.length == 0 || textureSizes == null) {
            return Collections.emptyList();
        }
        List<Size> textureOutputs = Arrays.asList(textureSizes);
        List<Size> result = new ArrayList<>();
        for (Size size : highSpeedSizes) {
            if (textureOutputs.contains(size) && encoderSupportsSize(size)) {
                result.add(size);
            }
        }
        Collections.sort(result, new Comparator<Size>() {
            @Override public int compare(Size a, Size b) {
                long areaA = (long) a.getWidth() * a.getHeight();
                long areaB = (long) b.getWidth() * b.getHeight();
                return Long.compare(areaB, areaA);
            }
        });
        return result;
    }

    List<Integer> getExternalSupportedFrameRates(Size size) {
        if (streamMap == null || characteristics == null || size == null) {
            return Collections.emptyList();
        }
        Size[] textureSizes = streamMap.getOutputSizes(SurfaceTexture.class);
        if (textureSizes == null || !Arrays.asList(textureSizes).contains(size)
                || !encoderSupportsSize(size)) {
            return Collections.emptyList();
        }
        Range<Integer>[] ranges = characteristics.get(
                CameraCharacteristics.CONTROL_AE_AVAILABLE_TARGET_FPS_RANGES);
        if (ranges == null || ranges.length == 0) return Collections.emptyList();

        long minDurationNs = 0L;
        try {
            minDurationNs = streamMap.getOutputMinFrameDuration(SurfaceTexture.class, size);
        } catch (IllegalArgumentException ignored) {
            // Some HALs omit the duration for a SurfaceTexture output size.
        }
        int durationLimit = minDurationNs > 0L
                ? (int) Math.max(1L, 1_000_000_000L / minDurationNs) : 30;

        int[] commonRates = new int[]{15, 24, 25, 30, 48, 50, 60, 90};
        TreeSet<Integer> result = new TreeSet<>();
        for (Range<Integer> range : ranges) {
            for (int rate : commonRates) {
                if (range.contains(rate) && rate <= durationLimit
                        && encoderSupportsRate(size, rate)) {
                    result.add(rate);
                }
            }
        }
        return new ArrayList<>(result);
    }

    int getExternalRecommendedVideoBitRate(Size size, int fps) {
        return recommendedVideoBitRate(size, fps);
    }

    int getExternalMaxFrameRate(Size size) {
        List<Integer> rates = getExternalSupportedFrameRates(size);
        return rates.isEmpty() ? 0 : rates.get(rates.size() - 1);
    }

    private Range<Integer> findExternalFrameRateRange(Size size, int fps) {
        if (characteristics == null || streamMap == null || fps <= 0) return null;
        Range<Integer>[] ranges = characteristics.get(
                CameraCharacteristics.CONTROL_AE_AVAILABLE_TARGET_FPS_RANGES);
        if (ranges == null) return null;
        long minDurationNs = 0L;
        try {
            minDurationNs = streamMap.getOutputMinFrameDuration(SurfaceTexture.class, size);
        } catch (IllegalArgumentException ignored) { }
        int durationLimit = minDurationNs > 0L
                ? (int) Math.max(1L, 1_000_000_000L / minDurationNs) : 30;
        if (fps > durationLimit || !encoderSupportsRate(size, fps)) return null;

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

    boolean setExternalVideoMode(Size size, int fps) {
        if (size == null || !getExternalSupportedFrameRates(size).contains(fps)) return false;
        Range<Integer> range = findExternalFrameRateRange(size, fps);
        if (range == null || !configurePreviewBufferSize(size)) return false;

        boolean sizeChanged = selectedSize == null || !selectedSize.equals(size);
        selectedSize = size;
        selectedFps = fps;
        selectedFpsRange = range;
        if (imageHandler != null) {
            if (sizeChanged) recreateImageReader(size);
            else if (imageReader == null) createImageReader(size);
        }
        return true;
    }

    List<Range<Integer>> getExternalHighSpeedFrameRates(Size size) {
        if (streamMap == null || size == null
                || !getExternalHighSpeedCaptureSizes().contains(size)) {
            return Collections.emptyList();
        }
        Range<Integer>[] ranges;
        try {
            ranges = streamMap.getHighSpeedVideoFpsRangesFor(size);
        } catch (IllegalArgumentException e) {
            return Collections.emptyList();
        }
        if (ranges == null || ranges.length == 0) return Collections.emptyList();
        List<Range<Integer>> result = new ArrayList<>();
        for (Range<Integer> range : ranges) {
            // Offer only fixed-rate modes. Variable ranges can change the actual captured
            // rate with exposure and must not be presented as a guaranteed constant FPS.
            int fps = range.getUpper();
            if (range.getLower().equals(range.getUpper()) && fps >= 120
                    && encoderSupportsRate(size, fps) && !result.contains(range)) {
                result.add(range);
            }
        }
        Collections.sort(result, (a, b) -> Integer.compare(a.getUpper(), b.getUpper()));
        return result;
    }

    boolean supportsExternalEncoderRate(Size size, int fps) {
        return size != null && fps > 0 && encoderSupportsRate(size, fps);
    }

    void setExternalHighSpeedMode(Size size, int fps) {
        if (size == null || !getExternalHighSpeedCaptureSizes().contains(size)
                || !getExternalHighSpeedFrameRates(size).stream()
                        .anyMatch(range -> range.getLower() == fps && range.getUpper() == fps)
                || !configurePreviewBufferSize(size)) {
            throw new IllegalArgumentException("Unsupported Camera4 high-speed video mode.");
        }
        selectedSize = size;
        selectedFps = fps;
        selectedFpsRange = null;
        if (imageReader != null && !imageCaptureInFlight) {
            imageReader.close();
            imageReader = null;
        }
    }

    Surface getExternalStillCaptureSurface() {
        return imageReader == null ? null : imageReader.getSurface();
    }

    void applySettingsToExternalRequest(CaptureRequest.Builder builder) {
        applySettings(builder);
    }

    void captureStillForExternalSession(CameraDevice externalDevice,
                                        CameraCaptureSession externalSession,
                                        CaptureRequest.Builder repeatingRequest,
                                        boolean videoSnapshot) {
        if (externalDevice == null || externalSession == null || imageReader == null
                || imageCaptureInFlight) {
            notifyImageError(context.getString(R.string.frame_grab_busy));
            return;
        }
        try {
            createImageOutputTarget();
            CaptureRequest.Builder still = externalDevice.createCaptureRequest(videoSnapshot
                    ? CameraDevice.TEMPLATE_VIDEO_SNAPSHOT : CameraDevice.TEMPLATE_STILL_CAPTURE);
            still.addTarget(imageReader.getSurface());
            applySettings(still);
            still.set(CaptureRequest.JPEG_ORIENTATION, getOutputOrientation());
            if (videoSnapshot) {
                still.set(CaptureRequest.CONTROL_CAPTURE_INTENT,
                        CaptureRequest.CONTROL_CAPTURE_INTENT_VIDEO_SNAPSHOT);
            } else if (!manualFocus && characteristics != null) {
                int[] afModes = characteristics.get(CameraCharacteristics.CONTROL_AF_AVAILABLE_MODES);
                if (afModes != null) {
                    for (int mode : afModes) {
                        if (mode == CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE) {
                            still.set(CaptureRequest.CONTROL_AF_MODE, mode);
                            break;
                        }
                    }
                }
            }
            imageCaptureInFlight = true;
            externalSession.capture(still.build(), new CameraCaptureSession.CaptureCallback() {
                @Override public void onCaptureCompleted(CameraCaptureSession activeSession,
                        CaptureRequest request, android.hardware.camera2.TotalCaptureResult result) {
                    if (!videoSnapshot && repeatingRequest != null) {
                        try {
                            applySettings(repeatingRequest);
                            activeSession.setRepeatingRequest(repeatingRequest.build(), null, imageHandler);
                        } catch (Exception e) {
                            notifyError(context.getString(R.string.preview_restore_failed_format,
                                    e.getMessage()));
                        }
                    }
                }
                @Override public void onCaptureFailed(CameraCaptureSession activeSession,
                        CaptureRequest request, android.hardware.camera2.CaptureFailure failure) {
                    failImageCapture(context.getString(R.string.frame_grab_failed));
                    if (!videoSnapshot && repeatingRequest != null) {
                        try {
                            applySettings(repeatingRequest);
                            activeSession.setRepeatingRequest(repeatingRequest.build(), null, imageHandler);
                        } catch (Exception ignored) { }
                    }
                }
            }, imageHandler);
        } catch (Exception e) {
            failImageCapture(context.getString(R.string.frame_grab_failed_format, e.getMessage()));
        }
    }

    int getExternalOutputOrientation() {
        return getOutputOrientation();
    }

    void closeExternalCaptureResources() {
        if (imageReader != null) {
            imageReader.close();
            imageReader = null;
        }
        if (imageThread != null) {
            imageThread.quitSafely();
            imageThread = null;
            imageHandler = null;
        }
        if (imageCaptureInFlight) {
            failImageCapture(context.getString(R.string.frame_grab_cancelled));
        }
    }

    public CameraController(Context context) {
        this.context = context.getApplicationContext();
        manager = (CameraManager) this.context.getSystemService(Context.CAMERA_SERVICE);
    }

    public void open(SurfaceHolder holder, CameraBackend.Listener callback) {
        open(holder, null, callback);
    }

    public void open(SurfaceHolder holder, String preferredCameraId, CameraBackend.Listener callback) {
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
            avcEncoderCapabilities = discoverAvcEncoderCapabilities();
            imageThread = new HandlerThread("CinemaProImageCapture");
            imageThread.start();
            imageHandler = new Handler(imageThread.getLooper());
            selectedSize = getDefaultVideoSize();
            if (selectedSize == null) {
                callback.onError(context.getString(R.string.no_camera_video_sizes));
                return;
            }
            if (!configurePreviewBufferSize(selectedSize)) {
                callback.onError(context.getString(R.string.camera_preview_1080p_unavailable));
                return;
            }
            createImageReader(selectedSize);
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
        openingDevice = true;
        try {
            manager.openCamera(requestId, new CameraDevice.StateCallback() {
                @Override public void onOpened(CameraDevice camera) {
                    openingDevice = false;
                    if (closing || !requestId.equals(cameraId)) {
                        camera.close();
                        return;
                    }
                    device = camera;
                    startPreview();
                }
                @Override public void onDisconnected(CameraDevice camera) {
                    openingDevice = false;
                    camera.close();
                    if (device == camera) device = null;
                    if (requestId.equals(cameraId)) {
                        handleCameraOpenFailure(context.getString(R.string.camera_disconnected));
                    }
                }
                @Override public void onError(CameraDevice camera, int error) {
                    openingDevice = false;
                    camera.close();
                    if (device == camera) device = null;
                    if (requestId.equals(cameraId)) {
                        handleCameraOpenFailure(context.getString(R.string.camera2_error_format, error));
                    }
                }
                @Override public void onClosed(CameraDevice camera) {
                    openingDevice = false;
                    if (device == camera) device = null;
                    completePendingCloseCallback();
                }
            }, null);
        } catch (CameraAccessException | RuntimeException e) {
            openingDevice = false;
            completePendingCloseCallback();
            throw e;
        }
    }

    private void completePendingCloseCallback() {
        Runnable callback = pendingCloseCallback;
        pendingCloseCallback = null;
        if (callback != null) callback.run();
    }

    @Override
    public void close(Runnable onClosed) {
        boolean waitForDevice = device != null || openingDevice;
        pendingCloseCallback = onClosed;
        close();
        if (!waitForDevice) completePendingCloseCallback();
    }

    public List<String> getAvailableLensIds() {
        try {
            return new ArrayList<>(Arrays.asList(manager.getCameraIdList()));
        } catch (CameraAccessException e) {
            return Collections.emptyList();
        }
    }

    public String getCurrentCameraId() {
        return cameraId;
    }

    public String getCurrentLensLabel() {
        return getLensLabel(cameraId);
    }

    public String getLensLabel(String id) {
        if (id == null) return context.getString(R.string.lens_camera);
        try {
            CameraCharacteristics c = manager.getCameraCharacteristics(id);
            Integer facing = c.get(CameraCharacteristics.LENS_FACING);
            String side = facing != null && facing == CameraCharacteristics.LENS_FACING_FRONT
                    ? context.getString(R.string.lens_front)
                    : facing != null && facing == CameraCharacteristics.LENS_FACING_EXTERNAL
                    ? context.getString(R.string.lens_external)
                    : context.getString(R.string.lens_back);
            float[] focalLengths = c.get(CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS);
            StringBuilder optics = new StringBuilder();
            if (focalLengths != null) {
                for (float focal : focalLengths) {
                    if (optics.length() > 0) optics.append('/');
                    optics.append(String.format(Locale.US, "%.1fmm", focal));
                }
            }
            if (optics.length() == 0) optics.append(context.getString(R.string.lens_camera));
            return side + " · " + optics + " · ID " + id;
        } catch (CameraAccessException e) {
            return context.getString(R.string.lens_camera_id_format, id);
        }
    }

    public String getLensDetails(String id) {
        StringBuilder out = new StringBuilder();
        try {
            CameraCharacteristics c = manager.getCameraCharacteristics(id);
            Integer facing = c.get(CameraCharacteristics.LENS_FACING);
            String side = facing != null && facing == CameraCharacteristics.LENS_FACING_FRONT
                    ? "Front-facing" : facing != null && facing == CameraCharacteristics.LENS_FACING_EXTERNAL
                    ? "External" : "Rear-facing";
            out.append(side).append(" camera").append("\nCamera ID: ").append(id);

            appendFloatList(out, "Focal lengths", c.get(CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS), " mm");
            appendFloatList(out, "Apertures", c.get(CameraCharacteristics.LENS_INFO_AVAILABLE_APERTURES), "f/");

            Rect active = c.get(CameraCharacteristics.SENSOR_INFO_ACTIVE_ARRAY_SIZE);
            if (active != null) {
                out.append("\nActive sensor area: ").append(active.width()).append(" × ")
                        .append(active.height()).append(" px");
            }
            android.util.SizeF physical = c.get(CameraCharacteristics.SENSOR_INFO_PHYSICAL_SIZE);
            if (physical != null) {
                out.append("\nPhysical sensor: ").append(String.format(Locale.US, "%.2f × %.2f mm",
                        physical.getWidth(), physical.getHeight()));
            }
            Float minFocus = c.get(CameraCharacteristics.LENS_INFO_MINIMUM_FOCUS_DISTANCE);
            out.append("\nManual focus: ").append(minFocus != null && minFocus > 0f
                    ? String.format(Locale.US, "0–%.2f diopters", minFocus) : "Fixed focus");
            Float zoom = c.get(CameraCharacteristics.SCALER_AVAILABLE_MAX_DIGITAL_ZOOM);
            out.append("\nMaximum digital zoom: ").append(zoom == null
                    ? "Unknown" : String.format(Locale.US, "%.1f×", zoom));
            Boolean flash = c.get(CameraCharacteristics.FLASH_INFO_AVAILABLE);
            out.append("\nFlash: ").append(Boolean.TRUE.equals(flash) ? "Available" : "Unavailable");

            int[] stabilization = c.get(CameraCharacteristics.LENS_INFO_AVAILABLE_OPTICAL_STABILIZATION);
            boolean hasOis = false;
            if (stabilization != null) {
                for (int mode : stabilization) {
                    if (mode == CaptureRequest.LENS_OPTICAL_STABILIZATION_MODE_ON) hasOis = true;
                }
            }
            out.append("\nOptical stabilization: ").append(hasOis ? "Supported" : "Not advertised");

            Integer hardware = c.get(CameraCharacteristics.INFO_SUPPORTED_HARDWARE_LEVEL);
            String hardwareName = "Unknown";
            if (hardware != null) {
                switch (hardware) {
                    case CameraCharacteristics.INFO_SUPPORTED_HARDWARE_LEVEL_LIMITED: hardwareName = "LIMITED"; break;
                    case CameraCharacteristics.INFO_SUPPORTED_HARDWARE_LEVEL_FULL: hardwareName = "FULL"; break;
                    case CameraCharacteristics.INFO_SUPPORTED_HARDWARE_LEVEL_LEGACY: hardwareName = "LEGACY"; break;
                    case CameraCharacteristics.INFO_SUPPORTED_HARDWARE_LEVEL_3: hardwareName = "LEVEL 3"; break;
                    case CameraCharacteristics.INFO_SUPPORTED_HARDWARE_LEVEL_EXTERNAL: hardwareName = "EXTERNAL"; break;
                }
            }
            out.append("\nCamera2 hardware level: ").append(hardwareName);

            int[] afModes = c.get(CameraCharacteristics.CONTROL_AF_AVAILABLE_MODES);
            out.append("\nAutofocus modes: ");
            if (afModes == null || afModes.length == 0) out.append("Not advertised");
            else {
                List<String> modes = new ArrayList<>();
                for (int mode : afModes) {
                    switch (mode) {
                        case CaptureRequest.CONTROL_AF_MODE_OFF: modes.add("Off"); break;
                        case CaptureRequest.CONTROL_AF_MODE_AUTO: modes.add("Auto"); break;
                        case CaptureRequest.CONTROL_AF_MODE_MACRO: modes.add("Macro"); break;
                        case CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_VIDEO: modes.add("Continuous video"); break;
                        case CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE: modes.add("Continuous photo"); break;
                        case CaptureRequest.CONTROL_AF_MODE_EDOF: modes.add("EDOF"); break;
                    }
                }
                out.append(join(modes, ", "));
            }

            if (Build.VERSION.SDK_INT >= 28) {
                java.util.Set<String> physicalIds = c.getPhysicalCameraIds();
                if (physicalIds != null && !physicalIds.isEmpty()) {
                    out.append("\nPhysical camera IDs: ").append(join(new ArrayList<>(physicalIds), ", "));
                }
            }
            StreamConfigurationMap map = c.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP);
            if (map != null) {
                Size[] videoSizes = map.getOutputSizes(MediaRecorder.class);
                if (videoSizes != null && videoSizes.length > 0) {
                    Arrays.sort(videoSizes, (a, b) -> Long.compare(
                            (long) b.getWidth() * b.getHeight(), (long) a.getWidth() * a.getHeight()));
                    out.append("\nLargest video outputs: ");
                    for (int i = 0; i < Math.min(4, videoSizes.length); i++) {
                        if (i > 0) out.append(", ");
                        out.append(videoSizes[i].getWidth()).append("×").append(videoSizes[i].getHeight());
                    }
                }
            }
        } catch (Exception e) {
            out.append("\nDiscovery error: ").append(e.getMessage());
        }
        return out.toString();
    }

    private void appendFloatList(StringBuilder out, String label, float[] values, String suffix) {
        out.append("\n").append(label).append(": ");
        if (values == null || values.length == 0) {
            out.append("Not advertised");
            return;
        }
        for (int i = 0; i < values.length; i++) {
            if (i > 0) out.append(", ");
            if ("f/".equals(suffix)) {
                out.append("f/").append(String.format(Locale.US, "%.1f", values[i]));
            } else {
                out.append(String.format(Locale.US, "%.1f%s", values[i], suffix));
            }
        }
    }

    private static String join(List<String> values, String separator) {
        StringBuilder out = new StringBuilder();
        for (String value : values) {
            if (out.length() > 0) out.append(separator);
            out.append(value);
        }
        return out.toString();
    }

    public double getSensorAspectRatio() {
        if (characteristics == null) return 0d;
        Rect active = characteristics.get(CameraCharacteristics.SENSOR_INFO_ACTIVE_ARRAY_SIZE);
        if (active == null || active.height() == 0 || active.width() == 0) return 0d;
        return (double) Math.max(active.width(), active.height())
                / Math.min(active.width(), active.height());
    }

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
            recreateImageReader(selectedSize);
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
        recreateImageReader(selectedSize);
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

    private String findBackCamera() throws CameraAccessException {
        for (String id : manager.getCameraIdList()) {
            CameraCharacteristics c = manager.getCameraCharacteristics(id);
            Integer facing = c.get(CameraCharacteristics.LENS_FACING);
            if (facing != null && facing == CameraCharacteristics.LENS_FACING_BACK) return id;
        }
        String[] ids = manager.getCameraIdList();
        if (ids.length == 0) throw new IllegalStateException(context.getString(R.string.no_cameras_found));
        return ids[0];
    }

    private List<MediaCodecInfo.VideoCapabilities> discoverAvcEncoderCapabilities() {
        List<MediaCodecInfo.VideoCapabilities> result = new ArrayList<>();
        MediaCodecList codecList = new MediaCodecList(MediaCodecList.REGULAR_CODECS);
        for (MediaCodecInfo info : codecList.getCodecInfos()) {
            if (!info.isEncoder()) continue;
            for (String type : info.getSupportedTypes()) {
                if (!MediaFormat.MIMETYPE_VIDEO_AVC.equalsIgnoreCase(type)) continue;
                try {
                    MediaCodecInfo.CodecCapabilities capabilities = info.getCapabilitiesForType(type);
                    MediaCodecInfo.VideoCapabilities videoCapabilities =
                            capabilities.getVideoCapabilities();
                    if (videoCapabilities != null) {
                        result.add(videoCapabilities);
                    }
                } catch (IllegalArgumentException ignored) { }
            }
        }
        return result;
    }

    private boolean encoderSupportsSize(Size size) {
        if (avcEncoderCapabilities.isEmpty()) return true;
        for (MediaCodecInfo.VideoCapabilities capabilities : avcEncoderCapabilities) {
            if (capabilities.isSizeSupported(size.getWidth(), size.getHeight())) return true;
        }
        return false;
    }

    private boolean encoderSupportsRate(Size size, int fps) {
        if (avcEncoderCapabilities.isEmpty()) return fps <= 30;
        for (MediaCodecInfo.VideoCapabilities capabilities : avcEncoderCapabilities) {
            if (capabilities.areSizeAndRateSupported(size.getWidth(), size.getHeight(), fps)) return true;
        }
        return false;
    }

    private int recommendedVideoBitRate(Size size, int fps) {
        long target = (long) size.getWidth() * size.getHeight() * fps / 6L;
        for (MediaCodecInfo.VideoCapabilities capabilities : avcEncoderCapabilities) {
            if (capabilities.areSizeAndRateSupported(size.getWidth(), size.getHeight(), fps)) {
                android.util.Range<Integer> range = capabilities.getBitrateRange();
                return (int) Math.max(range.getLower(), Math.min(range.getUpper(), target));
            }
        }
        return (int) Math.max(4_000_000L, Math.min(24_000_000L, target));
    }

    public List<Size> getSupportedVideoSizes() {
        if (streamMap == null) return Collections.emptyList();
        Size[] sizes = streamMap.getOutputSizes(MediaRecorder.class);
        if (sizes == null || sizes.length == 0) return Collections.emptyList();
        List<Size> result = new ArrayList<>();
        for (Size size : sizes) {
            if (encoderSupportsSize(size) && !getSupportedFrameRates(size).isEmpty()) {
                result.add(size);
            }
        }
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
        if (characteristics == null || streamMap == null || size == null) return Collections.emptyList();
        Range<Integer>[] ranges = characteristics.get(CameraCharacteristics.CONTROL_AE_AVAILABLE_TARGET_FPS_RANGES);
        if (ranges == null || ranges.length == 0) return Collections.emptyList();

        long minDurationNs = 0L;
        try {
            minDurationNs = streamMap.getOutputMinFrameDuration(MediaRecorder.class, size);
        } catch (IllegalArgumentException ignored) {
            // Some HALs omit duration metadata for an otherwise advertised output size.
        }
        // A zero minimum-duration value means the HAL did not provide a per-size
        // throughput limit. Use a conservative 30 FPS ceiling rather than assuming
        // the camera can sustain the upper end of a global AE range at this size.
        int durationLimit = minDurationNs > 0L
                ? (int) Math.max(1L, 1_000_000_000L / minDurationNs) : 30;

        // This app uses a regular CameraCaptureSession. 90/120 FPS requires a
        // constrained high-speed session and must not be advertised as a normal mode.
        int[] commonRates = new int[]{15, 24, 25, 30, 48, 50, 60};
        TreeSet<Integer> result = new TreeSet<>();
        for (Range<Integer> range : ranges) {
            for (int rate : commonRates) {
                if (range.contains(rate) && rate <= durationLimit && encoderSupportsRate(size, rate)) {
                    result.add(rate);
                }
            }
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
            recreateImageReader(size);
            if (restartPreview) startPreview();
        }
        applyCurrentRequest();
        return true;
    }

    public Size getSelectedVideoSize() { return selectedSize; }
    public int getSelectedFrameRate() { return selectedFps; }
    public boolean isRecording() { return recording || recordingStarting; }
    public boolean isCaptureSessionReady() { return device != null && session != null; }

    private boolean supportsManualSensor() {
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

    public boolean supportsManualIso() {
        return supportsManualSensor()
                && characteristics.get(CameraCharacteristics.SENSOR_INFO_SENSITIVITY_RANGE) != null;
    }
    public boolean supportsManualExposure() {
        return supportsManualSensor()
                && characteristics.get(CameraCharacteristics.SENSOR_INFO_EXPOSURE_TIME_RANGE) != null;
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
    public int[] supportedEffectModes() {
        int[] modes = characteristics == null ? null : characteristics.get(CameraCharacteristics.CONTROL_AVAILABLE_EFFECTS);
        return modes == null ? new int[]{CaptureRequest.CONTROL_EFFECT_MODE_OFF} : modes;
    }
    public boolean supportsManualFocus() {
        if (characteristics == null) return false;
        Float distance = characteristics.get(CameraCharacteristics.LENS_INFO_MINIMUM_FOCUS_DISTANCE);
        int[] modes = characteristics.get(CameraCharacteristics.CONTROL_AF_AVAILABLE_MODES);
        return distance != null && distance > 0f && modes != null;
    }
    public float minimumFocusDistance() {
        Float distance = characteristics == null ? null
                : characteristics.get(CameraCharacteristics.LENS_INFO_MINIMUM_FOCUS_DISTANCE);
        return distance == null ? 0f : distance;
    }

    public void setManualFocus(boolean enabled, float distanceDiopters) {
        manualFocus = enabled;
        focusDistance = Math.max(0f, Math.min(minimumFocusDistance(), distanceDiopters));
        applyCurrentRequest();
    }
    public void setColorEffectMode(int mode) {
        colorEffectMode = mode;
        applyCurrentRequest();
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
            if (imageReader != null) outputs.add(imageReader.getSurface());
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
            long selectedExposure = clamp(exposureNs, range);
            builder.set(CaptureRequest.SENSOR_EXPOSURE_TIME, selectedExposure);
            long frameDuration = Math.max(1_000_000_000L / Math.max(1, selectedFps), selectedExposure);
            if (maxFrameDurationNs > 0L) {
                frameDuration = Math.min(frameDuration, maxFrameDurationNs);
            }
            builder.set(CaptureRequest.SENSOR_FRAME_DURATION, frameDuration);
        }
        builder.set(CaptureRequest.CONTROL_EFFECT_MODE, colorEffectMode);
        if (manualFocus && supportsManualFocus()) {
            builder.set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_OFF);
            builder.set(CaptureRequest.LENS_FOCUS_DISTANCE, focusDistance);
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
        if (recording || session == null || request == null) return;
        try {
            applySettings(request);
            session.setRepeatingRequest(request.build(), null, null);
        } catch (Exception e) {
            notifyError(context.getString(R.string.camera_settings_rejected_format, e.getMessage()));
        }
    }

    private void createImageReader(Size reference) {
        if (streamMap == null) return;
        Size[] jpegSizes = streamMap.getOutputSizes(ImageFormat.JPEG);
        if (jpegSizes == null || jpegSizes.length == 0) return;
        if (imageReader != null) {
            imageReader.close();
            imageReader = null;
        }

        double targetRatio = reference == null ? 16d / 9d
                : (double) reference.getWidth() / reference.getHeight();
        Size chosen = null;
        double bestRatioDelta = Double.MAX_VALUE;
        long bestArea = -1L;
        for (Size candidate : jpegSizes) {
            // A 1080p-or-smaller JPEG stream is more likely to coexist with
            // preview + MediaRecorder in a video-snapshot capture session.
            if (candidate.getWidth() > 1920 || candidate.getHeight() > 1080) continue;
            double ratio = (double) candidate.getWidth() / candidate.getHeight();
            double ratioDelta = Math.abs(ratio - targetRatio);
            long area = (long) candidate.getWidth() * candidate.getHeight();
            if (ratioDelta < bestRatioDelta - 0.0001
                    || (Math.abs(ratioDelta - bestRatioDelta) <= 0.0001 && area > bestArea)) {
                chosen = candidate;
                bestRatioDelta = ratioDelta;
                bestArea = area;
            }
        }
        if (chosen == null) {
            chosen = jpegSizes[0];
            for (Size candidate : jpegSizes) {
                if ((long) candidate.getWidth() * candidate.getHeight()
                        < (long) chosen.getWidth() * chosen.getHeight()) chosen = candidate;
            }
        }

        imageReader = ImageReader.newInstance(chosen.getWidth(), chosen.getHeight(),
                ImageFormat.JPEG, 2);
        imageReader.setOnImageAvailableListener(this::onImageAvailable, imageHandler);
    }
    private void recreateImageReader(Size size) {
        createImageReader(size);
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
        if (device == null || session == null || imageReader == null || imageCaptureInFlight
                || recordingStarting) {
            notifyImageError(context.getString(R.string.frame_grab_busy));
            return;
        }
        try {
            createImageOutputTarget();
            boolean videoSnapshot = recording;
            CaptureRequest.Builder still = device.createCaptureRequest(videoSnapshot
                    ? CameraDevice.TEMPLATE_VIDEO_SNAPSHOT
                    : CameraDevice.TEMPLATE_STILL_CAPTURE);
            still.addTarget(imageReader.getSurface());
            applySettings(still);
            still.set(CaptureRequest.JPEG_ORIENTATION, getOutputOrientation());
            if (videoSnapshot) {
                still.set(CaptureRequest.CONTROL_CAPTURE_INTENT,
                        CaptureRequest.CONTROL_CAPTURE_INTENT_VIDEO_SNAPSHOT);
            } else if (!manualFocus) {
                int[] afModes = characteristics.get(CameraCharacteristics.CONTROL_AF_AVAILABLE_MODES);
                if (afModes != null) {
                    for (int mode : afModes) {
                        if (mode == CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE) {
                            still.set(CaptureRequest.CONTROL_AF_MODE, mode);
                            break;
                        }
                    }
                }
            }

            imageCaptureInFlight = true;
            session.capture(still.build(), new CameraCaptureSession.CaptureCallback() {
                @Override public void onCaptureCompleted(CameraCaptureSession activeSession,
                        CaptureRequest request, android.hardware.camera2.TotalCaptureResult result) {
                    if (!videoSnapshot) restorePreviewRequest();
                }

                @Override public void onCaptureFailed(CameraCaptureSession activeSession,
                        CaptureRequest request, android.hardware.camera2.CaptureFailure failure) {
                    failImageCapture(context.getString(R.string.frame_grab_failed));
                    if (!videoSnapshot) restorePreviewRequest();
                }
            }, imageHandler);
        } catch (Exception e) {
            failImageCapture(context.getString(R.string.frame_grab_failed_format, e.getMessage()));
        }
    }
    private void restorePreviewRequest() {
        if (session == null || request == null) return;
        try {
            applySettings(request);
            session.setRepeatingRequest(request.build(), null, imageHandler);
        } catch (Exception e) {
            notifyError(context.getString(R.string.preview_restore_failed_format, e.getMessage()));
        }
    }

    private void createImageOutputTarget() throws IOException {
        String fileName = "CinemaPro_Grab_" +
                new SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(new Date()) + ".jpg";
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ContentValues values = new ContentValues();
            values.put(MediaStore.Images.Media.DISPLAY_NAME, fileName);
            values.put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg");
            values.put(MediaStore.Images.Media.RELATIVE_PATH,
                    Environment.DIRECTORY_PICTURES + "/CinemaPro");
            values.put(MediaStore.Images.Media.IS_PENDING, 1);
            imageOutputUri = context.getContentResolver().insert(
                    MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values);
            if (imageOutputUri == null) throw new IOException(context.getString(R.string.media_store_image_create_failed));
        } else {
            File directory = new File(context.getExternalFilesDir(Environment.DIRECTORY_PICTURES),
                    "CinemaPro");
            if (!directory.exists() && !directory.mkdirs()) {
                throw new IOException(context.getString(R.string.camera_images_dir_failed));
            }
            imageOutputFile = new File(directory, fileName);
        }
    }

    private void onImageAvailable(ImageReader reader) {
        Image image = null;
        try {
            image = reader.acquireNextImage();
            if (image == null) return;
            ByteBuffer buffer = image.getPlanes()[0].getBuffer();
            byte[] bytes = new byte[buffer.remaining()];
            buffer.get(bytes);
            saveCapturedImage(bytes);
        } catch (Exception e) {
            failImageCapture(context.getString(R.string.frame_grab_save_failed_format, e.getMessage()));
        } finally {
            if (image != null) image.close();
        }
    }

    private void saveCapturedImage(byte[] bytes) throws IOException {
        String location;
        if (imageOutputUri != null) {
            try (OutputStream output = context.getContentResolver().openOutputStream(imageOutputUri, "w")) {
                if (output == null) throw new IOException(context.getString(R.string.media_store_image_open_failed));
                output.write(bytes);
                output.flush();
            }
            ContentValues values = new ContentValues();
            values.put(MediaStore.Images.Media.IS_PENDING, 0);
            context.getContentResolver().update(imageOutputUri, values, null, null);
            location = imageOutputUri.toString();
        } else if (imageOutputFile != null) {
            try (OutputStream output = new java.io.FileOutputStream(imageOutputFile)) {
                output.write(bytes);
                output.flush();
            }
            android.media.MediaScannerConnection.scanFile(context,
                    new String[]{imageOutputFile.getAbsolutePath()}, new String[]{"image/jpeg"}, null);
            location = imageOutputFile.getAbsolutePath();
        } else {
            throw new IOException(context.getString(R.string.media_store_image_uninitialized));
        }

        imageCaptureInFlight = false;
        imageOutputUri = null;
        imageOutputFile = null;
        if (listener != null) listener.onImageCaptured(location);
    }

    private void failImageCapture(String message) {
        imageCaptureInFlight = false;
        if (imageOutputUri != null) {
            try { context.getContentResolver().delete(imageOutputUri, null, null); } catch (Exception ignored) { }
        }
        if (imageOutputFile != null) {
            //noinspection ResultOfMethodCallIgnored
            imageOutputFile.delete();
        }
        imageOutputUri = null;
        imageOutputFile = null;
        notifyImageError(message);
    }

    private void notifyImageError(String message) {
        if (listener != null) listener.onImageCaptureError(message);
    }

    public void startRecording(boolean withAudio) {
        if (device == null || recording || recordingStarting || selectedSize == null
                || selectedFpsRange == null || !previewBufferReady || session == null) {
            notifyError(context.getString(R.string.camera_not_ready_recording));
            return;
        }
        if (!getSupportedVideoSizes().contains(selectedSize)
                || !getSupportedFrameRates(selectedSize).contains(selectedFps)) {
            notifyError(context.getString(R.string.video_mode_not_supported));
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
                recorder.setAudioChannels(1);
            }
            recorder.setOnErrorListener((mediaRecorder, what, extra) -> {
                failRecording(context.getString(R.string.recorder_error_format, what, extra));
            });
            recorder.setOnInfoListener((mediaRecorder, what, extra) -> {
                if (what == MediaRecorder.MEDIA_RECORDER_INFO_MAX_DURATION_REACHED
                        || what == MediaRecorder.MEDIA_RECORDER_INFO_MAX_FILESIZE_REACHED) {
                    stopRecording();
                }
            });
            recorder.setVideoSize(selectedSize.getWidth(), selectedSize.getHeight());
            recorder.setVideoFrameRate(selectedFps);
            recorder.setVideoEncodingBitRate(recommendedVideoBitRate(selectedSize, selectedFps));
            recorder.setOrientationHint(getOutputOrientation());
            recorder.prepare();

            Surface recorderSurface = recorder.getSurface();
            if (session != null) {
                try { session.stopRepeating(); } catch (Exception ignored) { }
                session.close();
                session = null;
                request = null;
            }

            List<Surface> recordingOutputs = new ArrayList<>();
            recordingOutputs.add(previewSurface);
            recordingOutputs.add(recorderSurface);
            if (imageReader != null) recordingOutputs.add(imageReader.getSurface());
            device.createCaptureSession(recordingOutputs, new CameraCaptureSession.StateCallback() {
                @Override public void onConfigured(CameraCaptureSession configured) {
                    if (device == null || recorder == null) {
                        configured.close();
                        failRecording(context.getString(R.string.camera_closed_before_recording));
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
                        failRecording(context.getString(R.string.recorder_start_failed_format, e.getMessage()));
                    }
                }
                @Override public void onConfigureFailed(CameraCaptureSession failed) {
                    failRecording(context.getString(R.string.recording_session_config_failed));
                }
            }, null);
        } catch (Exception e) {
            failRecording(context.getString(R.string.recording_setup_failed_format, e.getMessage()));
        }
    }

    public void stopRecording() {
        stopRecordingInternal(true);
    }

    private void stopRecordingInternal(boolean restartPreview) {
        if (!recording && !recordingStarting) return;
        boolean saved = false;
        String failure = null;
        try {
            if (session != null) {
                try { session.stopRepeating(); } catch (Exception ignored) { }
            }
            if (recorder != null && recording) {
                recorder.stop();
                saved = true;
            }
        } catch (Exception e) {
            saved = hasOutputData();
            failure = context.getString(R.string.recording_finalize_failed_format, e.getMessage())
                    + (saved ? " " + context.getString(R.string.partial_file_warning) : "");
        }
        String location = saved ? outputLocation() : null;
        releaseRecorder();
        publishOutput(saved);
        recording = false;
        recordingStarting = false;
        if (session != null) {
            session.close();
            session = null;
        }
        request = null;
        clearOutputReferences();
        if (failure != null) notifyError(failure);
        if (listener != null) listener.onRecordingStopped(location);
        if (restartPreview && !closing && device != null
                && previewSurface != null && previewSurface.isValid()) {
            startPreview();
        }
    }

    private void failRecording(String message) {
        if (!recording && !recordingStarting) return;
        boolean saved = false;
        if (recording && recorder != null) {
            try {
                recorder.stop();
                saved = true;
            } catch (Exception ignored) {
                saved = hasOutputData();
                if (saved) message += " " + context.getString(R.string.partial_file_warning);
            }
        }
        String location = saved ? outputLocation() : null;
        releaseRecorder();
        publishOutput(saved);
        recording = false;
        recordingStarting = false;
        if (session != null) {
            session.close();
            session = null;
        }
        request = null;
        clearOutputReferences();
        if (listener != null) listener.onError(message);
        if (listener != null) listener.onRecordingStopped(location);
        if (!closing && device != null && previewSurface != null && previewSurface.isValid()) {
            startPreview();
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

    private void createOutputTarget() throws IOException {
        String fileName = "CinemaPro_" + new SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(new Date()) + ".mp4";
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ContentValues values = new ContentValues();
            values.put(MediaStore.Video.Media.DISPLAY_NAME, fileName);
            values.put(MediaStore.Video.Media.MIME_TYPE, "video/mp4");
            values.put(MediaStore.Video.Media.RELATIVE_PATH, Environment.DIRECTORY_MOVIES + "/CinemaPro");
            values.put(MediaStore.Video.Media.IS_PENDING, 1);
            outputUri = context.getContentResolver().insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, values);
            if (outputUri == null) throw new IOException(context.getString(R.string.media_store_video_create_failed));
            outputDescriptor = context.getContentResolver().openFileDescriptor(outputUri, "w");
            if (outputDescriptor == null) throw new IOException(context.getString(R.string.media_store_video_open_failed));
        } else {
            File directory = new File(context.getExternalFilesDir(Environment.DIRECTORY_MOVIES), "CinemaPro");
            if (!directory.exists() && !directory.mkdirs()) throw new IOException(context.getString(R.string.camera_movies_dir_failed));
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
        int sensorOrientation = sensor == null ? 0 : sensor;
        Integer facing = characteristics == null
                ? null : characteristics.get(CameraCharacteristics.LENS_FACING);
        boolean frontFacing = facing != null
                && facing == CameraCharacteristics.LENS_FACING_FRONT;
        return frontFacing
                ? (sensorOrientation + rotation) % 360
                : (sensorOrientation - rotation + 360) % 360;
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
        closing = true;
        if (recording || recordingStarting) stopRecordingInternal(false);
        if (session != null) {
            session.close();
            session = null;
        }
        if (device != null) {
            device.close();
            device = null;
        }
        request = null;
        if (imageReader != null) {
            imageReader.close();
            imageReader = null;
        }
        requestedPreviewBufferSize = null;
        previewBufferReady = false;
        rollbackCameraState = null;
        switchingCamera = false;
        if (imageThread != null) {
            imageThread.quitSafely();
            imageThread = null;
            imageHandler = null;
        }
        if (imageCaptureInFlight) failImageCapture(context.getString(R.string.frame_grab_cancelled));
    }

    private void notifyError(String message) {
        if (listener != null) listener.onError(message);
    }
}
