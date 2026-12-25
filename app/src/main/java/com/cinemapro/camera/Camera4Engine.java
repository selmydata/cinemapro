package com.cinemapro.camera;

import android.content.Context;

/**
 * Experimental Camera4 engine with an independent camera session and GPU processing path.
 *
 * Camera4Backend owns capture, the GPU frame pipeline and the MediaRecorder Surface output.
 * CameraController is used only for capability/settings and still-capture helper operations.
 * Camera2Engine continues to use its original CameraController session and recorder path.
 */
public final class Camera4Engine extends CameraEngine {
    public static final String ID = "camera4";

    public Camera4Engine(Context context) {
        super(new Camera4Backend(context));
    }

    @Override public String getEngineId() { return ID; }
    @Override public String getDisplayName() { return "CAMERA4"; }
    @Override public boolean isExperimental() { return true; }
}
