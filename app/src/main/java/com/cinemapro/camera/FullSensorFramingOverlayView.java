package com.cinemapro.camera;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.view.View;

/** Draws recording and framing boundaries over the additional sensor-area preview. */
final class FullSensorFramingOverlayView extends View {
    private final Paint shadePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint stripePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint recordingBorderPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint framingBorderPaint = new Paint(Paint.ANTI_ALIAS_FLAG);

    private int previewLeft;
    private int previewTop;
    private int previewWidth;
    private int previewHeight;
    private double recordingAspectRatio;
    private double framingAspectRatio;

    FullSensorFramingOverlayView(Context context) {
        super(context);
        setWillNotDraw(false);
        shadePaint.setColor(0x88000000);
        stripePaint.setColor(0x99FFFFFF);
        stripePaint.setStrokeWidth(dp(1f));
        recordingBorderPaint.setColor(0xCCFFFFFF);
        recordingBorderPaint.setStyle(Paint.Style.STROKE);
        recordingBorderPaint.setStrokeWidth(dp(1f));
        framingBorderPaint.setColor(0xFFE8B64C);
        framingBorderPaint.setStyle(Paint.Style.STROKE);
        framingBorderPaint.setStrokeWidth(dp(1.25f));
    }

    void configure(int left, int top, int width, int height,
            double recordingRatio, double framingRatio) {
        previewLeft = left;
        previewTop = top;
        previewWidth = width;
        previewHeight = height;
        recordingAspectRatio = recordingRatio;
        framingAspectRatio = framingRatio;
        invalidate();
    }

    @Override protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        if (previewWidth <= 0 || previewHeight <= 0
                || recordingAspectRatio <= 0d || framingAspectRatio <= 0d) return;

        RectF sensor = new RectF(previewLeft, previewTop,
                previewLeft + previewWidth, previewTop + previewHeight);
        RectF output = fitInside(sensor, recordingAspectRatio);
        RectF frame = fitInside(sensor, framingAspectRatio);

        drawOutside(canvas, sensor, output, shadePaint);
        drawUnframedStripes(canvas, output, frame, sensor);
        canvas.drawRect(output, recordingBorderPaint);
        canvas.drawRect(frame, framingBorderPaint);
    }

    private void drawOutside(Canvas canvas, RectF outer, RectF inner, Paint paint) {
        canvas.drawRect(outer.left, outer.top, outer.right, inner.top, paint);
        canvas.drawRect(outer.left, inner.bottom, outer.right, outer.bottom, paint);
        canvas.drawRect(outer.left, inner.top, inner.left, inner.bottom, paint);
        canvas.drawRect(inner.right, inner.top, outer.right, inner.bottom, paint);
    }

    private void drawUnframedStripes(Canvas canvas, RectF output, RectF frame, RectF sensor) {
        RectF overlap = new RectF();
        Path unframed = new Path();
        unframed.setFillType(Path.FillType.EVEN_ODD);
        unframed.addRect(output, Path.Direction.CW);
        if (overlap.setIntersect(output, frame)) {
            unframed.addRect(overlap, Path.Direction.CW);
        }

        canvas.save();
        canvas.clipPath(unframed);
        float spacing = dp(11f);
        float height = sensor.height();
        for (float x = sensor.left - height; x < sensor.right; x += spacing) {
            canvas.drawLine(x, sensor.bottom, x + height, sensor.top, stripePaint);
        }
        canvas.restore();
    }

    private RectF fitInside(RectF bounds, double aspectRatio) {
        float width = bounds.width();
        float height = bounds.height();
        double boundsRatio = width / height;
        if (aspectRatio > boundsRatio) {
            height = (float) (width / aspectRatio);
        } else {
            width = (float) (height * aspectRatio);
        }
        float left = bounds.centerX() - width / 2f;
        float top = bounds.centerY() - height / 2f;
        return new RectF(left, top, left + width, top + height);
    }

    private float dp(float value) {
        return value * getResources().getDisplayMetrics().density;
    }
}
