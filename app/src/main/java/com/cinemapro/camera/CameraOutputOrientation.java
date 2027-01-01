package com.cinemapro.camera;

import android.content.Context;
import android.hardware.camera2.CameraCharacteristics;
import android.view.Surface;
import android.view.WindowManager;

/** Calculates JPEG and MediaRecorder orientation from display and sensor rotation. */
final class CameraOutputOrientation {
    private CameraOutputOrientation() { }

    static int calculate(Context context, CameraCharacteristics characteristics) {
        int rotation = 0;
        WindowManager manager = (WindowManager) context.getSystemService(Context.WINDOW_SERVICE);
        if (manager != null && manager.getDefaultDisplay() != null) {
            switch (manager.getDefaultDisplay().getRotation()) {
                case Surface.ROTATION_90: rotation = 90; break;
                case Surface.ROTATION_180: rotation = 180; break;
                case Surface.ROTATION_270: rotation = 270; break;
                default: rotation = 0;
            }
        }

        Integer sensor = characteristics == null ? 0
                : characteristics.get(CameraCharacteristics.SENSOR_ORIENTATION);
        int sensorOrientation = sensor == null ? 0 : sensor;
        Integer facing = characteristics == null ? null
                : characteristics.get(CameraCharacteristics.LENS_FACING);
        boolean frontFacing = facing != null
                && facing == CameraCharacteristics.LENS_FACING_FRONT;

        return frontFacing
                ? (sensorOrientation + rotation) % 360
                : (sensorOrientation - rotation + 360) % 360;
    }
}
