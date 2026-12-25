package com.cinemapro.camera;

import android.content.Context;

/**
 * Experimental Camera4 engine.
 *
 * This first foundation phase deliberately uses a private Camera2-backed backend while the
 * Camera4 pipeline is built out. It has its own backend object and therefore its own camera
 * device/session lifecycle; it does not share mutable session state with Camera2Engine.
 *
 * Future Camera4 processing belongs behind this engine's CameraBackend boundary. Do not add
 * Camera4 behavior to CameraController or change Camera2Engine to implement it.
 */
public final class Camera4Engine extends CameraEngine {
    public static final String ID = "camera4";

    public Camera4Engine(Context context) {
        super(new CameraController(context));
    }

    @Override public String getEngineId() { return ID; }
    @Override public String getDisplayName() { return "CAMERA4"; }
    @Override public boolean isExperimental() { return true; }
}
