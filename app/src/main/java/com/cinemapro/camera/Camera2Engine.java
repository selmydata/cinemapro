package com.cinemapro.camera;

import android.content.Context;

/** Stable engine that owns the existing Camera2 capture backend. */
public final class Camera2Engine extends CameraEngine {
    public static final String ID = "camera2";

    public Camera2Engine(Context context) {
        super(new CameraController(context));
    }

    @Override public String getEngineId() { return ID; }
    @Override public String getDisplayName() { return "CAMERA2"; }
    @Override public boolean isExperimental() { return false; }
}
