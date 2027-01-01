package com.cinemapro.camera;

import android.app.Activity;
import android.util.Size;
import android.view.Gravity;
import android.view.SurfaceView;
import android.view.View;
import android.widget.FrameLayout;

/** Owns preview surface sizing and the aspect-ratio guide/mask layout. */
final class PreviewLayoutController {
    private final Activity activity;

    PreviewLayoutController(Activity activity) {
        this.activity = activity;
    }

    void adjustPreviewBounds(Size selectedSize, SurfaceView preview, double targetAspectRatio) {
        if (selectedSize == null || preview == null) return;
        FrameLayout container = activity.findViewById(R.id.viewfinder_container);
        if (container == null) return;

        int availableWidth = container.getWidth()
                - container.getPaddingLeft() - container.getPaddingRight();
        int availableHeight = container.getHeight()
                - container.getPaddingTop() - container.getPaddingBottom();
        if (availableWidth <= 0 || availableHeight <= 0) return;

        double sourceRatio = (double) selectedSize.getWidth() / selectedSize.getHeight();
        int previewWidth = availableWidth;
        int previewHeight = (int) Math.round(previewWidth / sourceRatio);
        if (previewHeight > availableHeight) {
            previewHeight = availableHeight;
            previewWidth = (int) Math.round(previewHeight * sourceRatio);
        }

        preview.setLayoutParams(new FrameLayout.LayoutParams(
                previewWidth, previewHeight, Gravity.CENTER));
        updateAspectFraming(previewWidth, previewHeight, targetAspectRatio);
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

    private void setAspectMask(View mask, int width, int height, int gravity) {
        if (width <= 0 || height <= 0) {
            mask.setVisibility(View.GONE);
            return;
        }
        mask.setLayoutParams(new FrameLayout.LayoutParams(width, height, gravity));
        mask.setVisibility(View.VISIBLE);
    }
}
