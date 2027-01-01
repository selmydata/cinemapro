package com.cinemapro.camera;

import android.content.Context;
import android.view.MotionEvent;
import android.widget.LinearLayout;

/**
 * Linear panel that can be dismissed with a rightward swipe.
 *
 * It only handles gesture recognition; the owner decides what dismissal means.
 */
final class SwipeDismissLayout extends LinearLayout {
    private final Runnable onDismiss;
    private float downX;
    private float downY;
    private boolean trackingSwipe;

    SwipeDismissLayout(Context context, Runnable onDismiss) {
        super(context);
        this.onDismiss = onDismiss;
    }

    @Override public boolean dispatchTouchEvent(MotionEvent event) {
        if (event.getAction() == MotionEvent.ACTION_DOWN) {
            downX = event.getX();
            downY = event.getY();
            trackingSwipe = false;
        } else if (event.getAction() == MotionEvent.ACTION_MOVE) {
            float dx = event.getX() - downX;
            float dy = event.getY() - downY;
            if (dx > dp(28) && Math.abs(dx) > Math.abs(dy) * 1.25f) {
                if (!trackingSwipe) {
                    MotionEvent cancel = MotionEvent.obtain(event);
                    cancel.setAction(MotionEvent.ACTION_CANCEL);
                    super.dispatchTouchEvent(cancel);
                    cancel.recycle();
                }
                trackingSwipe = true;
                return true;
            }
            if (trackingSwipe) return true;
        } else if (event.getAction() == MotionEvent.ACTION_UP) {
            float dx = event.getX() - downX;
            float dy = event.getY() - downY;
            if (trackingSwipe && dx > dp(48) && Math.abs(dx) > Math.abs(dy)) {
                if (onDismiss != null) onDismiss.run();
                trackingSwipe = false;
                return true;
            }
            trackingSwipe = false;
        } else if (event.getAction() == MotionEvent.ACTION_CANCEL) {
            trackingSwipe = false;
        }
        return super.dispatchTouchEvent(event);
    }

    private int dp(float value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }
}
