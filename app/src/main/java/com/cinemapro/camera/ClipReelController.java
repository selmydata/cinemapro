package com.cinemapro.camera;

import android.graphics.Bitmap;
import android.view.Gravity;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.List;

/** Renders the recent-media strip below the camera workspace. */
final class ClipReelController {
    interface Host {
        int dp(float value);
        Bitmap loadMediaThumbnail(MainActivity.MediaItem item);
        void openMediaItem(MainActivity.MediaItem item);
    }

    private final Host host;

    ClipReelController(Host host) {
        this.host = host;
    }

    void render(LinearLayout reel, HorizontalScrollView reelScroll,
            List<MainActivity.MediaItem> items, String emptyMessage) {
        reel.removeAllViews();
        if (emptyMessage != null) {
            addEmptyState(reel, emptyMessage);
            return;
        }

        int count = Math.min(items.size(), 12);
        for (int i = 0; i < count; i++) addItem(reel, items.get(i));
        reelScroll.post(() -> reelScroll.scrollTo(0, 0));
    }

    private void addEmptyState(LinearLayout reel, String message) {
        TextView empty = new TextView(reel.getContext());
        empty.setText(message);
        empty.setTextColor(0xFF686D73);
        empty.setTextSize(10f);
        empty.setGravity(Gravity.CENTER_VERTICAL);
        empty.setPadding(host.dp(12), 0, host.dp(12), 0);
        reel.addView(empty, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.MATCH_PARENT));
    }

    private void addItem(LinearLayout reel, MainActivity.MediaItem item) {
        FrameLayout tile = new FrameLayout(reel.getContext());
        tile.setBackgroundColor(0xFF22262A);
        tile.setContentDescription(item.name);
        ImageView thumbnail = new ImageView(reel.getContext());
        thumbnail.setScaleType(ImageView.ScaleType.CENTER_CROP);
        thumbnail.setBackgroundColor(0xFF22262A);
        Bitmap bitmap = host.loadMediaThumbnail(item);
        if (bitmap != null) thumbnail.setImageBitmap(bitmap);
        tile.addView(thumbnail, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));

        TextView kind = new TextView(reel.getContext());
        kind.setText(item.video ? "VIDEO" : "FRAME");
        kind.setTextColor(0xFFFFFFFF);
        kind.setTextSize(8f);
        kind.setLetterSpacing(0.06f);
        kind.setPadding(host.dp(5), host.dp(2), host.dp(5), host.dp(2));
        kind.setBackgroundColor(0xAA000000);
        FrameLayout.LayoutParams kindParams = new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM | Gravity.START);
        tile.addView(kind, kindParams);
        tile.setOnClickListener(v -> host.openMediaItem(item));

        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(host.dp(104), host.dp(62));
        params.setMargins(host.dp(4), host.dp(4), host.dp(4), host.dp(4));
        reel.addView(tile, params);
    }
}
