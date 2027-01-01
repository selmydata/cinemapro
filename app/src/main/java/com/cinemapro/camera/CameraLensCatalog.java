package com.cinemapro.camera;

import android.graphics.Rect;
import android.hardware.camera2.CameraAccessException;
import android.hardware.camera2.CameraCharacteristics;
import android.hardware.camera2.CameraManager;
import android.hardware.camera2.CaptureRequest;
import android.media.MediaRecorder;
import android.os.Build;
import android.util.Size;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

/** Discovers Camera2 lens IDs and formats the characteristics exposed for each lens. */
final class CameraLensCatalog {
    private final android.content.Context context;
    private final CameraManager manager;

    CameraLensCatalog(android.content.Context context, CameraManager manager) {
        this.context = context;
        this.manager = manager;
    }

    List<String> getAvailableLensIds() {
        List<String> ids;
        try {
            ids = new ArrayList<>(Arrays.asList(manager.getCameraIdList()));
        } catch (CameraAccessException e) {
            return Collections.emptyList();
        }
        for (int candidate = 0; candidate < 16; candidate++) {
            String id = String.valueOf(candidate);
            if (!ids.contains(id) && canDescribeCamera(id)) ids.add(id);
        }
        return ids;
    }

    private boolean canDescribeCamera(String id) {
        try {
            return manager.getCameraCharacteristics(id)
                    .get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP) != null;
        } catch (CameraAccessException | IllegalArgumentException | SecurityException e) {
            return false;
        }
    }

    String getLensLabel(String id) {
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

    String getLensDetails(String id) {
        StringBuilder out = new StringBuilder();
        try {
            CameraCharacteristics c = manager.getCameraCharacteristics(id);
            Integer facing = c.get(CameraCharacteristics.LENS_FACING);
            String side = facing != null && facing == CameraCharacteristics.LENS_FACING_FRONT
                    ? "Front-facing" : facing != null && facing == CameraCharacteristics.LENS_FACING_EXTERNAL
                    ? "External" : "Rear-facing";
            out.append(side).append(" camera").append("\nCamera ID: ").append(id);

            appendFloatList(out, "Focal lengths",
                    c.get(CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS), " mm");
            appendFloatList(out, "Apertures",
                    c.get(CameraCharacteristics.LENS_INFO_AVAILABLE_APERTURES), "f/");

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
            android.hardware.camera2.params.StreamConfigurationMap map =
                    c.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP);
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

    double getSensorAspectRatio(CameraCharacteristics characteristics) {
        if (characteristics == null) return 0d;
        Rect active = characteristics.get(CameraCharacteristics.SENSOR_INFO_ACTIVE_ARRAY_SIZE);
        if (active == null || active.height() == 0 || active.width() == 0) return 0d;
        return (double) Math.max(active.width(), active.height())
                / Math.min(active.width(), active.height());
    }

    String findBackCamera() throws CameraAccessException {
        for (String id : manager.getCameraIdList()) {
            CameraCharacteristics c = manager.getCameraCharacteristics(id);
            Integer facing = c.get(CameraCharacteristics.LENS_FACING);
            if (facing != null && facing == CameraCharacteristics.LENS_FACING_BACK) return id;
        }
        String[] ids = manager.getCameraIdList();
        if (ids.length == 0) throw new IllegalStateException(context.getString(R.string.no_cameras_found));
        return ids[0];
    }
}
