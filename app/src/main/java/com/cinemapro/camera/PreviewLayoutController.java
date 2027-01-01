package com.cinemapro.camera;

import android.app.Activity;
import android.util.Size;
import android.view.Gravity;
import android.view.SurfaceView;
import android.view.View;
import android.widget.FrameLayout;

/** Owns preview surface sizing and framing guides for standard and full-sensor preview modes. */
final class PreviewLayoutController {
    private final Activity activity;
    private FullSensorFramingOverlayView fullSensorOverlay;

    PreviewLayoutController(Activity activity) {
        this.activity = activity;
    }

    void adjustPreviewBounds(Size selectedSize, SurfaceView preview, double targetAspectRatio) {
        adjustPreviewBounds(selectedSize, preview, targetAspectRatio, false, 0d);
    }

    void adjustPreviewBounds(Size selectedSize, SurfaceView preview, double targetAspectRatio,
            boolean fullSensorFraming, double fullSensorAspectRatio) {
        if (selectedSize == null || preview == null) return;
        FrameLayout container = activity.findViewById(R.id.viewfinder_container);
        if (container == null) return;

        int availableWidth = container.getWidth()
                - container.getPaddingLeft() - container.getPaddingRight();
        int availableHeight = container.getHeight()
                - container.getPaddingTop() - container.getPaddingBottom();
        if (availableWidth <= 0 || availableHeight <= 0) return;

        double recordingRatio = (double) selectedSize.getWidth() / selectedSize.getHeight();
        double previewRatio = fullSensorFraming && fullSensorAspectRatio > 0d
                ? fullSensorAspectRatio : recordingRatio;
        int previewWidth = availableWidth;
        int previewHeight = (int) Math.round(previewWidth / previewRatio);
        if (previewHeight > availableHeight) {
            previewHeight = availableHeight;
            previewWidth = (int) Math.round(previewHeight * previewRatio);
        }

        preview.setLayoutParams(new FrameLayout.LayoutParams(
                previewWidth, previewHeight, Gravity.CENTER));
        updateAspectFraming(previewWidth, previewHeight, targetAspectRatio);

        View top = activity.findViewById(R.id.aspect_mask_top);
        View bottom = activity.findViewById(R.id.aspect_mask_bottom);
        View left = activity.findViewById(R.id.aspect_mask_left);
        View right = activity.findViewById(R.id.aspect_mask_right);

        if (fullSensorFraming && fullSensorAspectRatio > 0d) {
            setMaskVisibility(top, View.GONE);
            setMaskVisibility(bottom, View.GONE);
            setMaskVisibility(left, View.GONE);
            setMaskVisibility(right, View.GONE);

            FullSensorFramingOverlayView overlay = ensureFullSensorOverlay(container);
            if (overlay != null) {
                int previewLeft = Math.max(0, (availableWidth - previewWidth) / 2);
                int previewTop = Math.max(0, (availableHeight - previewHeight) / 2);
                overlay.configure(previewLeft, previewTop, previewWidth, previewHeight,
                        recordingRatio, targetAspectRatio);
                overlay.setVisibility(View.VISIBLE);
            }
        } else if (fullSensorOverlay != null) {
            fullSensorOverlay.setVisibility(View.GONE);
        }
    }

    private FullSensorFramingOverlayView ensureFullSensorOverlay(FrameLayout container) {
        if (fullSensorOverlay != null) return fullSensorOverlay;
        View guides = activity.findViewById(R.id.frame_lines);
        if (guides == null) return null;

        fullSensorOverlay = new FullSensorFramingOverlayView(activity);
        fullSensorOverlay.setClickable(false);
        fullSensorOverlay.setFocusable(false);
        int guideIndex = container.indexOfChild(guides);
        if (guideIndex < 0) guideIndex = container.getChildCount();
        container.addView(fullSensorOverlay, guideIndex,
                new FrameLayout.LayoutParams(
                        FrameLayout.LayoutParams.MATCH_PARENT,
                        FrameLayout.LayoutParams.MATCH_PARENT));
        return fullSensorOverlay;
    }

    private void updateAspectFraming(int previewWidth, int previewHeight, double targetRatio) {
        View guides = activity.findViewById(R.id.frame_lines);
        View top = activity.findViewById(R.id.aspect_mask_top);
        View bottom = activity.findViewById(R.id.aspect_mask_bottom);
        View left = activity.findViewById(R.id.aspect_mask_left);
        View right = activity.findViewById(R.id.aspect_mask_right);
        if (guides == null || top == null || bottom == null || left == null || right == null) return;

        double sourceRatio = (double) previewWidth / previewHeight;
        int frameWidth = previewWidth;
        int frameHeight = previewHeight;
        if (targetRatio > sourceRatio) {
            frameHeight = Math.max(1, (int) Math.round(previewWidth / targetRatio));
        } else if (targetRatio < sourceRatio) {
            frameWidth = Math.max(1, (int) Math.round(previewHeight * targetRatio));
        }

        guides.setLayoutParams(new FrameLayout.LayoutParams(frameWidth, frameHeight, Gravity.CENTER));
        int horizontalInset = Math.max(0, (previewWidth - frameWidth) / 2);
        int verticalInset = Math.max(0, (previewHeight - frameHeight) / 2);

        setAspectMask(top, previewWidth, verticalInset, Gravity.TOP | Gravity.CENTER_HORIZONTAL);
        setAspectMask(bottom, previewWidth, verticalInset, Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
        setAspectMask(left, horizontalInset, previewHeight, Gravity.LEFT | Gravity.CENTER_VERTICAL);
        setAspectMask(right, horizontalInset, previewHeight, Gravity.RIGHT | Gravity.CENTER_VERTICAL);
    }

    private void setMaskVisibility(View mask, int visibility) {
        if (mask != null) mask.setVisibility(visibility);
    }

    private void setAspectMask(View mask, int width, int height, int gravity) {
        if (width <= 0 || height <= 0) {
            mask.setVisibility(View.GONE);
            return;
        }
        mask.setLayoutParams(new FrameLayout.LayoutParams(width, height, gravity));
        mask.setVisibility(View.VISIBLE);
    }
}
