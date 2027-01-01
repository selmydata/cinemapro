package com.cinemapro.camera;

import android.net.Uri;

/** Immutable MediaStore record used by the Cinema Library and recent clip reel. */
final class CinemaMediaItem {
    final Uri uri;
    final String name;
    final String mimeType;
    final long dateAdded;
    final boolean video;

    CinemaMediaItem(Uri uri, String name, String mimeType, long dateAdded, boolean video) {
        this.uri = uri;
        this.name = name;
        this.mimeType = mimeType;
        this.dateAdded = dateAdded;
        this.video = video;
    }
}
