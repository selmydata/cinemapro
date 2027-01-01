package com.cinemapro.camera;

import android.content.Context;
import android.hardware.camera2.CameraCaptureSession;
import android.hardware.camera2.CameraDevice;
import android.hardware.camera2.CaptureRequest;
import android.hardware.camera2.params.StreamConfigurationMap;
import android.util.Size;
import android.view.Surface;
import android.view.SurfaceHolder;

import java.util.ArrayList;
import java.util.List;

/** Owns SurfaceHolder buffer negotiation and the preview capture-session lifecycle. */
final class CameraPreviewSessionController {
    interface Host {
        Context previewContext();
        SurfaceHolder previewHolder();
        Surface previewSurface();
        Surface stillCaptureSurface();
        StreamConfigurationMap previewStreamMap();
        CameraDevice previewDevice();
        CameraCaptureSession previewSession();
        boolean isPreviewRecording();
        boolean isPreviewClosing();
        void applyPreviewSettings(CaptureRequest.Builder builder);
        boolean isCurrentPreviewDevice(CameraDevice expected);
        void onPreviewSessionConfigured(CameraDevice expected, CameraCaptureSession configured,
                CaptureRequest.Builder request);
        void onPreviewSessionConfigureFailed(CameraDevice expected);
        void onPreviewSessionStartFailed(CameraDevice expected, String message);
    }

    private final Host host;
    private Size requestedPreviewBufferSize;
    private boolean previewBufferReady;

    CameraPreviewSessionController(Host host) {
        this.host = host;
    }

    boolean configurePreviewBufferSize(Size videoSize) {
        SurfaceHolder previewHolder = host.previewHolder();
        StreamConfigurationMap streamMap = host.previewStreamMap();
        if (previewHolder == null || streamMap == null || videoSize == null) return false;
        Size[] previewSizes = streamMap.getOutputSizes(SurfaceHolder.class);
        if (previewSizes == null || previewSizes.length == 0) return false;
        double targetRatio = (double) videoSize.getWidth() / videoSize.getHeight();
        Size best = null;
        double bestRatioDelta = Double.MAX_VALUE;
        long bestArea = -1L;
        for (Size candidate : previewSizes) {
            if (candidate.getWidth() > 1920 || candidate.getHeight() > 1080) continue;
            double ratio = (double) candidate.getWidth() / candidate.getHeight();
            double delta = Math.abs(ratio - targetRatio);
            long area = (long) candidate.getWidth() * candidate.getHeight();
            if (delta < bestRatioDelta - 0.0001
                    || (Math.abs(delta - bestRatioDelta) <= 0.0001 && area > bestArea)) {
                best = candidate;
                bestRatioDelta = delta;
                bestArea = area;
            }
        }
        if (best == null) {
            requestedPreviewBufferSize = null;
            previewBufferReady = false;
            return false;
        }

        requestedPreviewBufferSize = best;
        android.graphics.Rect frame = previewHolder.getSurfaceFrame();
        previewBufferReady = frame.width() == best.getWidth()
                && frame.height() == best.getHeight();
        if (!previewBufferReady) {
            previewHolder.setFixedSize(best.getWidth(), best.getHeight());
        }
        return true;
    }

    boolean isBufferReady() {
        return previewBufferReady;
    }

    void onPreviewSurfaceChanged(int width, int height) {
        if (requestedPreviewBufferSize == null) return;
        previewBufferReady = width == requestedPreviewBufferSize.getWidth()
                && height == requestedPreviewBufferSize.getHeight();
        if (previewBufferReady && host.previewDevice() != null && host.previewSession() == null
                && !host.isPreviewRecording()) {
            startPreview();
        }
    }

    void startPreview() {
        CameraDevice device = host.previewDevice();
        Surface previewSurface = host.previewSurface();
        if (device == null || previewSurface == null || !previewSurface.isValid()
                || !previewBufferReady || host.previewSession() != null) return;
        try {
            final CameraDevice sessionDevice = device;
            CaptureRequest.Builder previewRequest =
                    sessionDevice.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW);
            previewRequest.addTarget(previewSurface);
            List<Surface> outputs = new ArrayList<>();
            outputs.add(previewSurface);
            Surface imageSurface = host.stillCaptureSurface();
            if (imageSurface != null) outputs.add(imageSurface);
            host.applyPreviewSettings(previewRequest);
            device.createCaptureSession(outputs, new CameraCaptureSession.StateCallback() {
                @Override public void onConfigured(CameraCaptureSession configured) {
                    if (!host.isCurrentPreviewDevice(sessionDevice) || host.isPreviewClosing()) {
                        configured.close();
                        return;
                    }
                    host.onPreviewSessionConfigured(sessionDevice, configured, previewRequest);
                }

                @Override public void onConfigureFailed(CameraCaptureSession failed) {
                    failed.close();
                    if (!host.isCurrentPreviewDevice(sessionDevice) || host.isPreviewClosing()) return;
                    host.onPreviewSessionConfigureFailed(sessionDevice);
                }
            }, null);
        } catch (Exception e) {
            host.onPreviewSessionStartFailed(device,
                    host.previewContext().getString(
                            R.string.camera_preview_start_failed_format, e.getMessage()));
        }
    }

    void reset() {
        requestedPreviewBufferSize = null;
        previewBufferReady = false;
    }
}
