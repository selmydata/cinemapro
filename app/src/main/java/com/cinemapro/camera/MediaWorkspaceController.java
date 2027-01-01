package com.cinemapro.camera;

import android.app.Activity;
import android.graphics.Bitmap;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.Collections;
import java.util.List;
import java.util.Locale;

/** Coordinates media discovery, the full library, the recent reel, and clip numbering. */
final class MediaWorkspaceController implements ClipGalleryController.Host, ClipReelController.Host {
    interface Host {
        Activity activity();
        int dp(float value);
        String projectName();
        boolean recording();
        void requestLegacyStoragePermission();
    }

    private final Activity activity;
    private final Host host;
    private final CinemaMediaRepository repository;
    private final ClipGalleryController gallery;
    private final ClipReelController reel;

    MediaWorkspaceController(Host host) {
        this.host = host;
        activity = host.activity();
        repository = new CinemaMediaRepository(activity);
        gallery = new ClipGalleryController(activity, this);
        reel = new ClipReelController(this);
    }

    void showClips() {
        if (!repository.canRead()) {
            host.requestLegacyStoragePermission();
            return;
        }
        List<CinemaMediaItem> items = repository.query();
        gallery.show(items, host.projectName());
    }

    void refreshClipSummary() {
        LinearLayout reelView = activity.findViewById(R.id.clip_reel);
        HorizontalScrollView reelScroll = activity.findViewById(R.id.clip_reel_scroll);
        if (reelView == null || reelScroll == null) return;
        if (!repository.canRead()) {
            reel.render(reelView, reelScroll, Collections.emptyList(),
                    "STORAGE PERMISSION REQUIRED");
            return;
        }
        List<CinemaMediaItem> items = repository.query();
        reel.render(reelView, reelScroll, items,
                items.isEmpty() ? "NO CLIPS RECORDED" : null);
    }

    String nextVideoClipNumber() {
        if (activity.findViewById(R.id.clip_number) == null
                || !repository.canRead() || host.recording()) return null;
        int videos = 0;
        for (CinemaMediaItem item : repository.query()) {
            if (item.video) videos++;
        }
        return String.format(Locale.US, "%03d", videos + 1);
    }

    @Override public int dp(float value) {
        return host.dp(value);
    }

    @Override public Bitmap loadMediaThumbnail(CinemaMediaItem item) {
        return repository.loadThumbnail(item, dp(104), dp(62));
    }

    @Override public void openMediaItem(CinemaMediaItem item) {
        repository.open(item);
    }
}
