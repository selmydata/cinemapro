package com.cinemapro.camera;

import android.content.Context;

/** Creates an isolated camera engine instance for the selected engine ID. */
public final class CameraEngineFactory {
    public static final String CAMERA2 = Camera2Engine.ID;
    public static final String CAMERA4 = Camera4Engine.ID;

    private CameraEngineFactory() { }

    public static String normalizeEngineId(String engineId) {
        return CAMERA4.equals(engineId) ? CAMERA4 : CAMERA2;
    }

    public static CameraEngine create(Context context, String engineId) {
        if (CAMERA4.equals(normalizeEngineId(engineId))) {
            return new Camera4Engine(context);
        }
        return new Camera2Engine(context);
    }

    public static String getDisplayName(String engineId) {
        return CAMERA4.equals(normalizeEngineId(engineId)) ? "CAMERA4" : "CAMERA2";
    }
}
