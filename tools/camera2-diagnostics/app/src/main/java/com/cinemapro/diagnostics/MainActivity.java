package com.cinemapro.diagnostics;

import android.Manifest;
import android.app.Activity;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.ImageFormat;
import android.hardware.camera2.CameraAccessException;
import android.hardware.camera2.CameraCaptureSession;
import android.hardware.camera2.CameraCharacteristics;
import android.hardware.camera2.CameraDevice;
import android.hardware.camera2.CameraManager;
import android.hardware.camera2.CaptureFailure;
import android.hardware.camera2.CaptureRequest;
import android.hardware.camera2.params.OutputConfiguration;
import android.hardware.camera2.params.SessionConfiguration;
import android.media.Image;
import android.media.ImageReader;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.HandlerThread;
import android.util.Range;
import android.util.Size;
import android.util.SizeF;
import android.graphics.SurfaceTexture;
import android.widget.Button;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.Executor;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;

public final class MainActivity extends Activity {
    private static final int REQUEST_CAMERA = 4102;
    private static final int TEST_TIMEOUT_MS = 7000;
    private static final int ROUTE_TIMEOUT_MS = 14000;

    private CameraManager cameraManager;
    private HandlerThread cameraThread;
    private Handler cameraHandler;
    private TextView statusView;
    private TextView reportView;
    private Button scanButton;
    private Button openButton;
    private Button routeButton;
    private Button shareButton;
    private final List<CameraRecord> cameraRecords = new ArrayList<>();
    private String latestReport = "No report yet.";

    private static final class CameraRecord {
        final String id;
        final CameraCharacteristics characteristics;
        final Set<String> physicalIds;

        CameraRecord(String id, CameraCharacteristics characteristics, Set<String> physicalIds) {
            this.id = id;
            this.characteristics = characteristics;
            this.physicalIds = physicalIds;
        }
    }

    private static final class RouteRecord {
        final String parentId;
        final String physicalId;

        RouteRecord(String parentId, String physicalId) {
            this.parentId = parentId;
            this.physicalId = physicalId;
        }
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_main);

        cameraManager = (CameraManager) getSystemService(CAMERA_SERVICE);
        statusView = findViewById(R.id.text_status);
        reportView = findViewById(R.id.text_report);
        scanButton = findViewById(R.id.button_scan);
        openButton = findViewById(R.id.button_open_tests);
        routeButton = findViewById(R.id.button_route_tests);
        shareButton = findViewById(R.id.button_share);

        cameraThread = new HandlerThread("Camera2Diagnostics");
        cameraThread.start();
        cameraHandler = new Handler(cameraThread.getLooper());

        scanButton.setOnClickListener(v -> scanCameras());
        openButton.setOnClickListener(v -> runIndependentOpenTests());
        routeButton.setOnClickListener(v -> runPhysicalRouteTests());
        shareButton.setOnClickListener(v -> shareReport());

        if (hasCameraPermission()) {
            scanCameras();
        } else {
            requestPermissions(new String[]{Manifest.permission.CAMERA}, REQUEST_CAMERA);
        }
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode == REQUEST_CAMERA) {
            if (grantResults.length > 0 && grantResults[0] == PackageManager.PERMISSION_GRANTED) {
                scanCameras();
            } else {
                setStatus("Camera permission was denied. Grant permission to inspect Camera2 devices.");
                setReport("No camera information was collected because permission was denied.");
            }
        }
    }

    private boolean hasCameraPermission() {
        return checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED;
    }

    private void scanCameras() {
        if (!hasCameraPermission()) {
            requestPermissions(new String[]{Manifest.permission.CAMERA}, REQUEST_CAMERA);
            return;
        }
        setStatus("Querying CameraManager.getCameraIdList()…");
        setButtonsEnabled(false);
        cameraHandler.post(() -> {
            StringBuilder report = new StringBuilder();
            cameraRecords.clear();
            report.append("CAMERA2 DIAGNOSTICS\n");
            report.append("Android: ").append(Build.VERSION.RELEASE)
                    .append(" (API ").append(Build.VERSION.SDK_INT).append(")\n");
            report.append("Device: ").append(Build.MANUFACTURER).append(' ')
                    .append(Build.MODEL).append("\n\n");
            try {
                String[] ids = cameraManager.getCameraIdList();
                report.append("CameraManager.getCameraIdList() returned ")
                        .append(ids.length).append(" framework-visible ID(s).\n");
                for (String id : ids) {
                    CameraCharacteristics c = cameraManager.getCameraCharacteristics(id);
                    Set<String> physicalIds = Build.VERSION.SDK_INT >= 28
                            ? new LinkedHashSet<>(c.getPhysicalCameraIds())
                            : Collections.emptySet();
                    cameraRecords.add(new CameraRecord(id, c, physicalIds));
                    appendCameraDetails(report, id, c, physicalIds);
                }
                if (ids.length == 0) {
                    report.append("\nNo framework-visible cameras were returned.");
                }
                report.append("\nINTERPRETATION\n");
                report.append("- Only the IDs above are included in independent-open tests.\n");
                report.append("- Physical IDs listed under a logical camera are tested through that parent.\n");
                report.append("- A HAL device count is not the same as the app-visible Camera2 ID count.\n");
            } catch (SecurityException e) {
                report.append("Permission/security error: ").append(messageOf(e));
            } catch (CameraAccessException | IllegalArgumentException e) {
                report.append("Camera discovery error: ").append(messageOf(e));
            }
            publishReport(report.toString());
            setButtonsEnabled(true);
            setStatus("Discovery finished. Framework-visible IDs: " + cameraRecords.size());
        });
    }

    private void appendCameraDetails(StringBuilder out, String id, CameraCharacteristics c,
                                     Set<String> physicalIds) {
        out.append("\n==================================================\n");
        out.append("FRAMEWORK CAMERA ID: ").append(id).append("\n");
        Integer facing = c.get(CameraCharacteristics.LENS_FACING);
        out.append("Facing: ").append(facingName(facing)).append("\n");
        out.append("Focal lengths: ").append(floatArray(c.get(
                CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS), " mm")).append("\n");
        out.append("Apertures: ").append(floatArray(c.get(
                CameraCharacteristics.LENS_INFO_AVAILABLE_APERTURES), " f/")).append("\n");

        Size pixelArray = c.get(CameraCharacteristics.SENSOR_INFO_PIXEL_ARRAY_SIZE);
        out.append("Pixel array: ").append(sizeName(pixelArray)).append("\n");
        SizeF physicalSize = c.get(CameraCharacteristics.SENSOR_INFO_PHYSICAL_SIZE);
        out.append("Physical sensor: ").append(physicalSize == null ? "not advertised"
                : String.format(java.util.Locale.US, "%.2f × %.2f mm",
                physicalSize.getWidth(), physicalSize.getHeight())).append("\n");
        android.graphics.Rect active = c.get(CameraCharacteristics.SENSOR_INFO_ACTIVE_ARRAY_SIZE);
        out.append("Active array: ").append(active == null ? "not advertised"
                : active.width() + " × " + active.height() + " px").append("\n");
        out.append("Camera2 hardware level: ").append(hardwareLevel(
                c.get(CameraCharacteristics.INFO_SUPPORTED_HARDWARE_LEVEL))).append("\n");
        out.append("Capabilities: ").append(capabilities(c)).append("\n");

        if (Build.VERSION.SDK_INT >= 28) {
            Integer sync = c.get(CameraCharacteristics.LOGICAL_MULTI_CAMERA_SENSOR_SYNC_TYPE);
            out.append("Logical sensor sync: ").append(syncName(sync)).append("\n");
        }
        out.append("Logical-camera physical IDs: ")
                .append(physicalIds.isEmpty() ? "none reported" : join(physicalIds, ", "))
                .append("\n");

        android.hardware.camera2.params.StreamConfigurationMap map =
                c.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP);
        if (map == null) {
            out.append("Output map: not advertised\n");
        } else {
            out.append("JPEG outputs: ").append(formatSizes(map.getOutputSizes(ImageFormat.JPEG))).append("\n");
            out.append("YUV outputs: ").append(formatSizes(map.getOutputSizes(ImageFormat.YUV_420_888))).append("\n");
            out.append("Preview outputs: ").append(formatSizes(map.getOutputSizes(SurfaceTexture.class))).append("\n");
            Size[] videoSizes = map.getOutputSizes(android.media.MediaRecorder.class);
            out.append("Video outputs: ").append(formatSizes(videoSizes)).append("\n");
            out.append("Video minimum frame duration: ").append(videoFrameDurations(map, videoSizes)).append("\n");
            out.append("Constrained high-speed FPS by size: ").append(highSpeedRanges(map)).append("\n");
        }

        Range<Integer>[] fpsRanges = c.get(CameraCharacteristics.CONTROL_AE_AVAILABLE_TARGET_FPS_RANGES);
        out.append("AE target FPS ranges: ").append(rangeArray(fpsRanges)).append("\n");
    }

    private String capabilities(CameraCharacteristics c) {
        int[] values = c.get(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES);
        if (values == null || values.length == 0) return "not advertised";
        List<String> names = new ArrayList<>();
        for (int value : values) {
            switch (value) {
                case CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES_BACKWARD_COMPATIBLE:
                    names.add("BACKWARD_COMPATIBLE"); break;
                case CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES_MANUAL_SENSOR:
                    names.add("MANUAL_SENSOR"); break;
                case CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES_MANUAL_POST_PROCESSING:
                    names.add("MANUAL_POST_PROCESSING"); break;
                case CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES_RAW:
                    names.add("RAW"); break;
                case CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES_PRIVATE_REPROCESSING:
                    names.add("PRIVATE_REPROCESSING"); break;
                case CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES_READ_SENSOR_SETTINGS:
                    names.add("READ_SENSOR_SETTINGS"); break;
                case CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES_BURST_CAPTURE:
                    names.add("BURST_CAPTURE"); break;
                case CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES_DEPTH_OUTPUT:
                    names.add("DEPTH_OUTPUT"); break;
                case CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES_YUV_REPROCESSING:
                    names.add("YUV_REPROCESSING"); break;
                case CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES_CONSTRAINED_HIGH_SPEED_VIDEO:
                    names.add("CONSTRAINED_HIGH_SPEED_VIDEO"); break;
                case CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES_MOTION_TRACKING:
                    names.add("MOTION_TRACKING"); break;
                case CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES_LOGICAL_MULTI_CAMERA:
                    names.add("LOGICAL_MULTI_CAMERA"); break;
                case CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES_MONOCHROME:
                    names.add("MONOCHROME"); break;
                default:
                    names.add("CAPABILITY_" + value); break;
            }
        }
        return join(names, ", ");
    }

    private String hardwareLevel(Integer value) {
        if (value == null) return "unknown";
        switch (value) {
            case CameraCharacteristics.INFO_SUPPORTED_HARDWARE_LEVEL_LIMITED: return "LIMITED";
            case CameraCharacteristics.INFO_SUPPORTED_HARDWARE_LEVEL_FULL: return "FULL";
            case CameraCharacteristics.INFO_SUPPORTED_HARDWARE_LEVEL_LEGACY: return "LEGACY";
            case CameraCharacteristics.INFO_SUPPORTED_HARDWARE_LEVEL_3: return "LEVEL_3";
            case CameraCharacteristics.INFO_SUPPORTED_HARDWARE_LEVEL_EXTERNAL: return "EXTERNAL";
            default: return "unknown (" + value + ")";
        }
    }

    private String facingName(Integer facing) {
        if (facing == null) return "unknown";
        if (facing == CameraCharacteristics.LENS_FACING_BACK) return "back";
        if (facing == CameraCharacteristics.LENS_FACING_FRONT) return "front";
        if (facing == CameraCharacteristics.LENS_FACING_EXTERNAL) return "external";
        return "unknown (" + facing + ")";
    }

    private String syncName(Integer sync) {
        if (sync == null) return "not advertised";
        if (sync == CameraCharacteristics.LOGICAL_MULTI_CAMERA_SENSOR_SYNC_TYPE_APPROXIMATE) return "APPROXIMATE";
        if (sync == CameraCharacteristics.LOGICAL_MULTI_CAMERA_SENSOR_SYNC_TYPE_CALIBRATED) return "CALIBRATED";
        return "unknown (" + sync + ")";
    }

    private String floatArray(float[] values, String suffix) {
        if (values == null || values.length == 0) return "not advertised";
        StringBuilder out = new StringBuilder();
        for (float value : values) {
            if (out.length() > 0) out.append(", ");
            if (suffix.startsWith(" f/")) {
                out.append(String.format(java.util.Locale.US, "f/%.2f", value));
            } else {
                out.append(String.format(java.util.Locale.US, "%.2f%s", value, suffix));
            }
        }
        return out.toString();
    }

    private String sizeName(Size size) {
        return size == null ? "not advertised" : size.getWidth() + " × " + size.getHeight() + " px";
    }

    private String formatSizes(Size[] values) {
        if (values == null || values.length == 0) return "not advertised";
        List<Size> sizes = new ArrayList<>(Arrays.asList(values));
        Collections.sort(sizes, Comparator.comparingLong(s -> (long) s.getWidth() * s.getHeight()));
        StringBuilder out = new StringBuilder();
        int limit = Math.min(8, sizes.size());
        for (int i = 0; i < limit; i++) {
            if (i > 0) out.append(", ");
            Size size = sizes.get(i);
            out.append(size.getWidth()).append('×').append(size.getHeight());
        }
        if (sizes.size() > limit) out.append(", … (").append(sizes.size()).append(" total)");
        return out.toString();
    }

    private String videoFrameDurations(
            android.hardware.camera2.params.StreamConfigurationMap map, Size[] sizes) {
        if (sizes == null || sizes.length == 0) return "not advertised";
        List<Size> ordered = new ArrayList<>(Arrays.asList(sizes));
        Collections.sort(ordered, Comparator.comparingLong(s -> (long) s.getWidth() * s.getHeight()));
        StringBuilder out = new StringBuilder();
        int limit = Math.min(12, ordered.size());
        for (int i = 0; i < limit; i++) {
            Size size = ordered.get(i);
            long durationNs;
            try {
                durationNs = map.getOutputMinFrameDuration(android.media.MediaRecorder.class, size);
            } catch (IllegalArgumentException e) {
                durationNs = 0L;
            }
            if (out.length() > 0) out.append("; ");
            out.append(size.getWidth()).append('×').append(size.getHeight()).append(": ");
            if (durationNs > 0L) {
                double ceiling = 1_000_000_000.0 / durationNs;
                out.append(durationNs).append(" ns, theoretical ceiling ")
                        .append(String.format(java.util.Locale.US, "%.1f fps", ceiling));
            } else {
                out.append("duration unknown");
            }
        }
        if (ordered.size() > limit) out.append("; …");
        return out.toString();
    }

    private String highSpeedRanges(android.hardware.camera2.params.StreamConfigurationMap map) {
        Size[] sizes = map.getHighSpeedVideoSizes();
        if (sizes == null || sizes.length == 0) return "not advertised";
        StringBuilder out = new StringBuilder();
        for (Size size : sizes) {
            Range<Integer>[] ranges;
            try {
                ranges = map.getHighSpeedVideoFpsRangesFor(size);
            } catch (IllegalArgumentException e) {
                continue;
            }
            if (ranges == null || ranges.length == 0) continue;
            if (out.length() > 0) out.append("; ");
            out.append(size.getWidth()).append('×').append(size.getHeight())
                    .append(": ").append(rangeArray(ranges));
        }
        return out.length() == 0 ? "sizes advertised but no ranges returned" : out.toString();
    }

    private String rangeArray(Range<Integer>[] ranges) {
        if (ranges == null || ranges.length == 0) return "not advertised";
        List<String> values = new ArrayList<>();
        for (Range<Integer> range : ranges) {
            values.add(range.getLower() + "–" + range.getUpper() + " fps");
        }
        return join(values, ", ");
    }

    private void runIndependentOpenTests() {
        if (!hasCameraPermission()) {
            requestPermissions(new String[]{Manifest.permission.CAMERA}, REQUEST_CAMERA);
            return;
        }
        if (cameraRecords.isEmpty()) {
            setStatus("Scan the Camera2 devices first.");
            return;
        }
        setButtonsEnabled(false);
        StringBuilder results = new StringBuilder(latestReport);
        results.append("\n\nINDEPENDENT OPEN TESTS\n");
        setStatus("Testing framework-visible camera IDs…");
        cameraHandler.post(() -> testOpenAt(0, results));
    }

    private void testOpenAt(int index, StringBuilder results) {
        if (index >= cameraRecords.size()) {
            results.append("\nIndependent-open tests finished.\n");
            publishReport(results.toString());
            setButtonsEnabled(true);
            setStatus("Independent-open tests finished.");
            return;
        }
        String id = cameraRecords.get(index).id;
        AtomicBoolean completed = new AtomicBoolean(false);
        final CameraDevice[] openedDevice = new CameraDevice[1];
        final Runnable[] timeout = new Runnable[1];
        Consumer<String> finish = result -> {
            if (!completed.compareAndSet(false, true)) return;
            cameraHandler.removeCallbacks(timeout[0]);
            if (openedDevice[0] != null) {
                try { openedDevice[0].close(); } catch (Exception ignored) {}
                openedDevice[0] = null;
            }
            results.append("ID ").append(id).append(": ").append(result).append("\n");
            publishReport(results.toString());
            testOpenAt(index + 1, results);
        };
        timeout[0] = () -> finish.accept("TIMEOUT after " + TEST_TIMEOUT_MS + " ms");
        cameraHandler.postDelayed(timeout[0], TEST_TIMEOUT_MS);
        try {
            cameraManager.openCamera(id, new CameraDevice.StateCallback() {
                @Override public void onOpened(CameraDevice camera) {
                    openedDevice[0] = camera;
                    finish.accept("OPEN OK");
                }
                @Override public void onDisconnected(CameraDevice camera) {
                    try { camera.close(); } catch (Exception ignored) {}
                    finish.accept("DISCONNECTED");
                }
                @Override public void onError(CameraDevice camera, int error) {
                    try { camera.close(); } catch (Exception ignored) {}
                    finish.accept("OPEN ERROR " + errorName(error));
                }
            }, cameraHandler);
        } catch (CameraAccessException | SecurityException | IllegalArgumentException e) {
            finish.accept("OPEN EXCEPTION: " + messageOf(e));
        }
    }

    private void runPhysicalRouteTests() {
        if (Build.VERSION.SDK_INT < 28) {
            setStatus("Physical-camera output routing requires Android 9.0 (API 28)+.");
            appendToReport("\nPHYSICAL ROUTING\nNot available on API " + Build.VERSION.SDK_INT + ".\n");
            return;
        }
        if (!hasCameraPermission()) {
            requestPermissions(new String[]{Manifest.permission.CAMERA}, REQUEST_CAMERA);
            return;
        }
        if (cameraRecords.isEmpty()) {
            setStatus("Scan the Camera2 devices first.");
            return;
        }
        List<RouteRecord> routes = new ArrayList<>();
        for (CameraRecord record : cameraRecords) {
            for (String physicalId : record.physicalIds) {
                routes.add(new RouteRecord(record.id, physicalId));
            }
        }
        StringBuilder results = new StringBuilder(latestReport);
        results.append("\n\nPHYSICAL OUTPUT ROUTE TESTS\n");
        if (routes.isEmpty()) {
            results.append("No logical-camera physical IDs were reported by the framework.\n");
            publishReport(results.toString());
            setStatus("No logical physical-camera routes were advertised.");
            return;
        }
        setButtonsEnabled(false);
        setStatus("Testing physical output routes through logical parent cameras…");
        cameraHandler.post(() -> testRouteAt(0, routes, results));
    }

    private void testRouteAt(int index, List<RouteRecord> routes, StringBuilder results) {
        if (index >= routes.size()) {
            results.append("\nPhysical output route tests finished.\n");
            publishReport(results.toString());
            setButtonsEnabled(true);
            setStatus("Physical output route tests finished.");
            return;
        }
        RouteRecord route = routes.get(index);
        AtomicBoolean completed = new AtomicBoolean(false);
        final CameraDevice[] device = new CameraDevice[1];
        final CameraCaptureSession[] session = new CameraCaptureSession[1];
        final ImageReader[] reader = new ImageReader[1];
        final Runnable[] timeout = new Runnable[1];

        Runnable cleanup = () -> {
            if (session[0] != null) {
                try { session[0].close(); } catch (Exception ignored) {}
                session[0] = null;
            }
            if (reader[0] != null) {
                try { reader[0].close(); } catch (Exception ignored) {}
                reader[0] = null;
            }
            if (device[0] != null) {
                try { device[0].close(); } catch (Exception ignored) {}
                device[0] = null;
            }
        };

        Consumer<String> finish = result -> {
            if (!completed.compareAndSet(false, true)) return;
            cameraHandler.removeCallbacks(timeout[0]);
            cleanup.run();
            results.append("Parent ").append(route.parentId)
                    .append(" → physical ").append(route.physicalId)
                    .append(": ").append(result).append("\n");
            publishReport(results.toString());
            testRouteAt(index + 1, routes, results);
        };

        timeout[0] = () -> finish.accept("TIMEOUT after " + ROUTE_TIMEOUT_MS + " ms");
        cameraHandler.postDelayed(timeout[0], ROUTE_TIMEOUT_MS);
        try {
            cameraManager.openCamera(route.parentId, new CameraDevice.StateCallback() {
                @Override public void onOpened(CameraDevice camera) {
                    device[0] = camera;
                    try {
                        CameraRecord parent = findRecord(route.parentId);
                        Size outputSize = chooseYuvSize(parent == null ? null : parent.characteristics);
                        reader[0] = ImageReader.newInstance(outputSize.getWidth(), outputSize.getHeight(),
                                ImageFormat.YUV_420_888, 2);
                        reader[0].setOnImageAvailableListener(source -> {
                            Image image = null;
                            try {
                                image = source.acquireLatestImage();
                                if (image != null) {
                                    int width = image.getWidth();
                                    int height = image.getHeight();
                                    finish.accept("FRAME RECEIVED (" + width + "×" + height + ")");
                                }
                            } catch (IllegalStateException e) {
                                finish.accept("IMAGE ERROR: " + messageOf(e));
                            } finally {
                                if (image != null) image.close();
                            }
                        }, cameraHandler);

                        OutputConfiguration output = new OutputConfiguration(reader[0].getSurface());
                        output.setPhysicalCameraId(route.physicalId);
                        Executor executor = command -> cameraHandler.post(command);
                        SessionConfiguration config = new SessionConfiguration(
                                SessionConfiguration.SESSION_REGULAR,
                                Collections.singletonList(output),
                                executor,
                                new CameraCaptureSession.StateCallback() {
                                    @Override public void onConfigured(CameraCaptureSession configured) {
                                        session[0] = configured;
                                        try {
                                            CaptureRequest.Builder request =
                                                    camera.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW);
                                            request.addTarget(reader[0].getSurface());
                                            configured.setRepeatingRequest(request.build(),
                                                    new CameraCaptureSession.CaptureCallback() {
                                                        @Override
                                                        public void onCaptureFailed(CameraCaptureSession s,
                                                                                    CaptureRequest r,
                                                                                    CaptureFailure failure) {
                                                            finish.accept("CAPTURE FAILED: " + failure.getReason());
                                                        }
                                                    }, cameraHandler);
                                        } catch (CameraAccessException | IllegalStateException e) {
                                            finish.accept("REQUEST ERROR: " + messageOf(e));
                                        }
                                    }

                                    @Override public void onConfigureFailed(CameraCaptureSession failed) {
                                        finish.accept("SESSION CONFIGURATION FAILED");
                                    }
                                });
                        camera.createCaptureSession(config);
                    } catch (CameraAccessException | IllegalArgumentException
                             | IllegalStateException | SecurityException e) {
                        finish.accept("ROUTE SETUP FAILED: " + messageOf(e));
                    }
                }

                @Override public void onDisconnected(CameraDevice camera) {
                    try { camera.close(); } catch (Exception ignored) {}
                    finish.accept("PARENT CAMERA DISCONNECTED");
                }

                @Override public void onError(CameraDevice camera, int error) {
                    try { camera.close(); } catch (Exception ignored) {}
                    finish.accept("PARENT OPEN ERROR: " + errorName(error));
                }
            }, cameraHandler);
        } catch (CameraAccessException | SecurityException | IllegalArgumentException e) {
            finish.accept("PARENT OPEN EXCEPTION: " + messageOf(e));
        }
    }

    private CameraRecord findRecord(String id) {
        for (CameraRecord record : cameraRecords) {
            if (record.id.equals(id)) return record;
        }
        return null;
    }

    private Size chooseYuvSize(CameraCharacteristics characteristics) {
        Size fallback = new Size(640, 480);
        if (characteristics == null) return fallback;
        android.hardware.camera2.params.StreamConfigurationMap map =
                characteristics.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP);
        if (map == null) return fallback;
        Size[] available = map.getOutputSizes(ImageFormat.YUV_420_888);
        if (available == null || available.length == 0) return fallback;
        Size selected = null;
        long selectedArea = Long.MAX_VALUE;
        for (Size size : available) {
            long area = (long) size.getWidth() * size.getHeight();
            if (size.getWidth() >= 320 && size.getHeight() >= 240 && area < selectedArea) {
                selected = size;
                selectedArea = area;
            }
        }
        return selected == null ? available[0] : selected;
    }

    private String errorName(int error) {
        switch (error) {
            case CameraDevice.StateCallback.ERROR_CAMERA_IN_USE: return "CAMERA_IN_USE";
            case CameraDevice.StateCallback.ERROR_MAX_CAMERAS_IN_USE: return "MAX_CAMERAS_IN_USE";
            case CameraDevice.StateCallback.ERROR_CAMERA_DISABLED: return "CAMERA_DISABLED";
            case CameraDevice.StateCallback.ERROR_CAMERA_DEVICE: return "CAMERA_DEVICE";
            case CameraDevice.StateCallback.ERROR_CAMERA_SERVICE: return "CAMERA_SERVICE";
            default: return "UNKNOWN(" + error + ")";
        }
    }

    private String messageOf(Exception e) {
        String message = e.getMessage();
        return message == null || message.trim().isEmpty()
                ? e.getClass().getSimpleName() : e.getClass().getSimpleName() + ": " + message;
    }

    private static String join(Iterable<String> values, String separator) {
        StringBuilder result = new StringBuilder();
        for (String value : values) {
            if (result.length() > 0) result.append(separator);
            result.append(value);
        }
        return result.toString();
    }

    private void shareReport() {
        Intent intent = new Intent(Intent.ACTION_SEND);
        intent.setType("text/plain");
        intent.putExtra(Intent.EXTRA_SUBJECT, "Camera2 Diagnostics report");
        intent.putExtra(Intent.EXTRA_TEXT, latestReport);
        startActivity(Intent.createChooser(intent, "Share Camera2 report"));
    }

    private void appendToReport(String addition) {
        publishReport(latestReport + addition);
    }

    private void publishReport(String value) {
        latestReport = value;
        runOnUiThread(() -> reportView.setText(value));
    }

    private void setStatus(String value) {
        runOnUiThread(() -> statusView.setText(value));
    }

    private void setButtonsEnabled(boolean enabled) {
        runOnUiThread(() -> {
            scanButton.setEnabled(enabled);
            openButton.setEnabled(enabled);
            routeButton.setEnabled(enabled);
            shareButton.setEnabled(true);
        });
    }

    private void setReport(String value) {
        publishReport(value);
    }

    @Override
    protected void onDestroy() {
        if (cameraThread != null) {
            cameraThread.quitSafely();
            try {
                cameraThread.join(1000);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
        super.onDestroy();
    }
}
