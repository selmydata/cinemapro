package com.cinemapro.camera;

import android.hardware.camera2.CameraCharacteristics;
import android.hardware.camera2.params.StreamConfigurationMap;
import android.media.MediaCodecInfo;
import android.media.MediaCodecList;
import android.media.MediaFormat;
import android.media.MediaRecorder;
import android.util.Range;
import android.util.Size;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.TreeSet;

/** Negotiates Camera2 video output sizes and frame rates against AVC encoder limits. */
final class CameraVideoCapabilities {
    private final List<MediaCodecInfo.VideoCapabilities> avcEncoderCapabilities;

    CameraVideoCapabilities() {
        avcEncoderCapabilities = discoverAvcEncoderCapabilities();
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
                    if (videoCapabilities != null) result.add(videoCapabilities);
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

    int recommendedVideoBitRate(Size size, int fps) {
        long target = (long) size.getWidth() * size.getHeight() * fps / 6L;
        for (MediaCodecInfo.VideoCapabilities capabilities : avcEncoderCapabilities) {
            if (capabilities.areSizeAndRateSupported(size.getWidth(), size.getHeight(), fps)) {
                Range<Integer> range = capabilities.getBitrateRange();
                return (int) Math.max(range.getLower(), Math.min(range.getUpper(), target));
            }
        }
        return (int) Math.max(4_000_000L, Math.min(24_000_000L, target));
    }

    List<Size> getSupportedVideoSizes(CameraCharacteristics characteristics,
            StreamConfigurationMap streamMap) {
        if (streamMap == null) return Collections.emptyList();
        Size[] sizes = streamMap.getOutputSizes(MediaRecorder.class);
        if (sizes == null || sizes.length == 0) return Collections.emptyList();
        List<Size> result = new ArrayList<>();
        for (Size size : sizes) {
            if (encoderSupportsSize(size)
                    && !getSupportedFrameRates(characteristics, streamMap, size).isEmpty()) {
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

    Size getDefaultVideoSize(CameraCharacteristics characteristics, StreamConfigurationMap streamMap) {
        List<Size> sizes = getSupportedVideoSizes(characteristics, streamMap);
        return sizes.isEmpty() ? null : sizes.get(0);
    }

    Size findVideoSize(CameraCharacteristics characteristics, StreamConfigurationMap streamMap,
            String value) {
        if (value == null) return null;
        for (Size size : getSupportedVideoSizes(characteristics, streamMap)) {
            if (CameraVideoModeFormatter.formatSize(size).equals(value)) return size;
        }
        return null;
    }

    List<Integer> getSupportedFrameRates(CameraCharacteristics characteristics,
            StreamConfigurationMap streamMap, Size size) {
        if (characteristics == null || streamMap == null || size == null) {
            return Collections.emptyList();
        }
        Range<Integer>[] ranges =
                characteristics.get(CameraCharacteristics.CONTROL_AE_AVAILABLE_TARGET_FPS_RANGES);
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

    int getMaxFrameRate(CameraCharacteristics characteristics, StreamConfigurationMap streamMap,
            Size size) {
        List<Integer> rates = getSupportedFrameRates(characteristics, streamMap, size);
        if (rates.isEmpty()) return 0;
        return rates.get(rates.size() - 1);
    }

    Range<Integer> findFrameRateRange(CameraCharacteristics characteristics,
            StreamConfigurationMap streamMap, Size size, int fps) {
        if (characteristics == null || fps <= 0) return null;
        Range<Integer>[] ranges =
                characteristics.get(CameraCharacteristics.CONTROL_AE_AVAILABLE_TARGET_FPS_RANGES);
        if (ranges == null) return null;
        long minDurationNs = 0L;
        try {
            minDurationNs = streamMap.getOutputMinFrameDuration(MediaRecorder.class, size);
        } catch (Exception ignored) { }
        int durationLimit = minDurationNs > 0L
                ? (int) Math.max(1L, 1_000_000_000L / minDurationNs) : Integer.MAX_VALUE;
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
}
