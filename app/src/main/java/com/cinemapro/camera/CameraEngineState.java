package com.cinemapro.camera;

import android.content.Context;
import android.hardware.camera2.CameraCaptureSession;
import android.hardware.camera2.CameraCharacteristics;
import android.hardware.camera2.CameraDevice;
import android.hardware.camera2.CameraManager;
import android.hardware.camera2.CaptureRequest;
import android.hardware.camera2.params.StreamConfigurationMap;
import android.util.Range;
import android.util.Size;
import android.view.Surface;
import android.view.SurfaceHolder;

/** Shared mutable state for one Camera2 engine instance. */
final class CameraEngineState {
    final Context context;
    final CameraManager manager;

    CameraDevice device;
    CameraCaptureSession session;
    CaptureRequest.Builder request;
    CameraCharacteristics characteristics;
    StreamConfigurationMap streamMap;
    String cameraId;

    Surface previewSurface;
    SurfaceHolder previewHolder;
    CameraController.Listener listener;
    boolean closing;

    Size selectedSize;
    int selectedFps = 30;
    Range<Integer> selectedFpsRange;
    long maxFrameDurationNs;
    boolean fullSensorFramingEnabled;

    CameraEngineState(Context context) {
        this.context = context.getApplicationContext();
        this.manager = (CameraManager) this.context.getSystemService(Context.CAMERA_SERVICE);
    }
}
