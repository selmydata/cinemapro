package com.cinemapro.camera;

import android.app.Activity;
import android.app.Dialog;
import android.graphics.Bitmap;
import android.graphics.drawable.ColorDrawable;
import android.view.View;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.text.SimpleDateFormat;

/** Renders the full-screen Cinema Library; media lookup and opening remain with the activity. */
final class ClipGalleryController {
    interface Host {
        int dp(float value);
        Bitmap loadMediaThumbnail(MainActivity.MediaItem item);
        void openMediaItem(MainActivity.MediaItem item);
    }

    private final Activity activity;
    private final Host host;

    ClipGalleryController(Activity activity, Host host) {
        this.activity = activity;
        this.host = host;
    }

    Dialog show(List<MainActivity.MediaItem> items, String projectName) {
        Dialog dialog = new Dialog(activity, android.R.style.Theme_Black_NoTitleBar_Fullscreen);
        View gallery = activity.getLayoutInflater().inflate(R.layout.dialog_clip_gallery, null, false);
        dialog.setContentView(gallery);

        ((TextView) gallery.findViewById(R.id.gallery_title))
                .setText(projectName + "  /  ALL FILES");
        ((TextView) gallery.findViewById(R.id.gallery_subtitle))
                .setText("Clips and frame grabs  ·  " + items.size());

        gallery.findViewById(R.id.gallery_back).setOnClickListener(v -> dialog.dismiss());
        gallery.findViewById(R.id.gallery_close).setOnClickListener(v -> dialog.dismiss());

        LinearLayout rows = gallery.findViewById(R.id.gallery_rows);
        TextView empty = gallery.findViewById(R.id.gallery_empty);
        View galleryScroll = gallery.findViewById(R.id.gallery_scroll);
        rows.removeAllViews();
        galleryScroll.setVisibility(items.isEmpty() ? View.GONE : View.VISIBLE);
        empty.setVisibility(items.isEmpty() ? View.VISIBLE : View.GONE);

        SimpleDateFormat dateFormat = new SimpleDateFormat("MMM d  ·  HH:mm", Locale.getDefault());
        for (int first = 0; first < items.size(); first += 2) {
            LinearLayout row = new LinearLayout(activity);
            row.setOrientation(LinearLayout.HORIZONTAL);

            for (int column = 0; column < 2; column++) {
                int index = first + column;
                if (index >= items.size()) {
                    View spacer = new View(activity);
                    row.addView(spacer, new LinearLayout.LayoutParams(0, host.dp(112), 1f));
                    continue;
                }

                MainActivity.MediaItem item = items.get(index);
                View tile = activity.getLayoutInflater().inflate(R.layout.item_clip_gallery, row, false);
                LinearLayout.LayoutParams tileParams =
                        new LinearLayout.LayoutParams(0, host.dp(112), 1f);
                tileParams.setMargins(host.dp(5), host.dp(5), host.dp(5), host.dp(5));
                row.addView(tile, tileParams);

                TextView clipTitle = tile.findViewById(R.id.gallery_clip_title);
                TextView clipMeta = tile.findViewById(R.id.gallery_clip_meta);
                TextView clipType = tile.findViewById(R.id.gallery_clip_duration);
                ImageView thumbnail = tile.findViewById(R.id.gallery_thumbnail);

                clipTitle.setText(item.name);
                clipMeta.setText((item.video ? "VIDEO" : "STILL FRAME")
                        + "  ·  " + dateFormat.format(new Date(item.dateAdded * 1000L)));
                clipType.setText("TAP TO OPEN");
                thumbnail.setContentDescription(
                        (item.video ? "Video thumbnail: " : "Frame thumbnail: ") + item.name);

                Bitmap bitmap = host.loadMediaThumbnail(item);
                if (bitmap != null) thumbnail.setImageBitmap(bitmap);
                tile.setOnClickListener(v -> {
                    dialog.dismiss();
                    host.openMediaItem(item);
                });
            }

            rows.addView(row, new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));
        }

        dialog.setCancelable(true);
        dialog.show();
        if (dialog.getWindow() != null) {
            dialog.getWindow().setBackgroundDrawable(new ColorDrawable(android.graphics.Color.BLACK));
            dialog.getWindow().setLayout(
                    android.view.WindowManager.LayoutParams.MATCH_PARENT,
                    android.view.WindowManager.LayoutParams.MATCH_PARENT);
        }
        return dialog;
    }
}
