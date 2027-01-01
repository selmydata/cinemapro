package com.cinemapro.camera;

import android.app.Activity;
import android.content.ContentUris;
import android.content.Intent;
import android.database.Cursor;
import android.graphics.Bitmap;
import android.net.Uri;
import android.os.Build;
import android.provider.MediaStore;
import android.util.Size;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/** Owns MediaStore discovery, thumbnail retrieval and opening saved Cinema Pro media. */
final class CinemaMediaRepository {
    private final Activity activity;

    CinemaMediaRepository(Activity activity) {
        this.activity = activity;
    }

    boolean canRead() {
        return Build.VERSION.SDK_INT >= 29
                || activity.checkSelfPermission(android.Manifest.permission.READ_EXTERNAL_STORAGE)
                == android.content.pm.PackageManager.PERMISSION_GRANTED;
    }

    List<CinemaMediaItem> query() {
        List<CinemaMediaItem> items = new ArrayList<>();
        queryCollection(items, MediaStore.Video.Media.EXTERNAL_CONTENT_URI, true);
        queryCollection(items, MediaStore.Images.Media.EXTERNAL_CONTENT_URI, false);
        Collections.sort(items, (a, b) -> Long.compare(b.dateAdded, a.dateAdded));
        return items;
    }

    private void queryCollection(List<CinemaMediaItem> items, Uri collection, boolean video) {
        String[] projection = new String[]{
                MediaStore.MediaColumns._ID,
                MediaStore.MediaColumns.DISPLAY_NAME,
                MediaStore.MediaColumns.MIME_TYPE,
                MediaStore.MediaColumns.DATE_ADDED
        };
        String selection;
        String[] selectionArgs;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            selection = MediaStore.MediaColumns.RELATIVE_PATH + "=?";
            selectionArgs = new String[]{(video
                    ? android.os.Environment.DIRECTORY_MOVIES
                    : android.os.Environment.DIRECTORY_PICTURES) + "/CinemaPro/"};
        } else {
            selection = MediaStore.MediaColumns.DATA + " LIKE ?";
            selectionArgs = new String[]{"%/CinemaPro/%"};
        }

        try (Cursor cursor = activity.getContentResolver().query(collection, projection, selection,
                selectionArgs, MediaStore.MediaColumns.DATE_ADDED + " DESC")) {
            if (cursor == null) return;
            int idColumn = cursor.getColumnIndexOrThrow(MediaStore.MediaColumns._ID);
            int nameColumn = cursor.getColumnIndexOrThrow(MediaStore.MediaColumns.DISPLAY_NAME);
            int mimeColumn = cursor.getColumnIndexOrThrow(MediaStore.MediaColumns.MIME_TYPE);
            int dateColumn = cursor.getColumnIndexOrThrow(MediaStore.MediaColumns.DATE_ADDED);
            while (cursor.moveToNext()) {
                long id = cursor.getLong(idColumn);
                String name = cursor.getString(nameColumn);
                String mime = cursor.getString(mimeColumn);
                long date = cursor.getLong(dateColumn);
                Uri itemUri = Uri.withAppendedPath(collection, String.valueOf(id));
                items.add(new CinemaMediaItem(itemUri, name == null ? "Untitled" : name,
                        mime == null ? (video ? "video/mp4" : "image/jpeg") : mime,
                        date, video));
            }
        } catch (Exception e) {
            Toast.makeText(activity, "Could not read Cinema Pro media: " + e.getMessage(),
                    Toast.LENGTH_LONG).show();
        }
    }

    Bitmap loadThumbnail(CinemaMediaItem item, int width, int height) {
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                return activity.getContentResolver().loadThumbnail(item.uri, new Size(width, height), null);
            }
            long id = ContentUris.parseId(item.uri);
            return item.video
                    ? MediaStore.Video.Thumbnails.getThumbnail(activity.getContentResolver(), id,
                            MediaStore.Video.Thumbnails.MINI_KIND, null)
                    : MediaStore.Images.Thumbnails.getThumbnail(activity.getContentResolver(), id,
                            MediaStore.Images.Thumbnails.MINI_KIND, null);
        } catch (Exception ignored) {
            return null;
        }
    }

    void open(CinemaMediaItem item) {
        try {
            Intent intent = new Intent(Intent.ACTION_VIEW);
            intent.setDataAndType(item.uri, item.mimeType);
            intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            activity.startActivity(intent);
        } catch (Exception e) {
            Toast.makeText(activity, "No app can open this file.", Toast.LENGTH_SHORT).show();
        }
    }
}
