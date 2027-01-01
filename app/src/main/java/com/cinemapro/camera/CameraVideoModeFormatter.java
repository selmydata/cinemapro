package com.cinemapro.camera;

import android.util.Size;

/** Formats video resolutions for selectors and readouts. */
final class CameraVideoModeFormatter {
    private CameraVideoModeFormatter() { }

    static String formatSize(Size size) {
        return size.getWidth() + "×" + size.getHeight();
    }

    static String formatResolutionLabel(Size size) {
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
}
