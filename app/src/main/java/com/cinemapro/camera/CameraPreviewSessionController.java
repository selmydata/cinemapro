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
        boolean isFullSensorFramingEnabled();
        double previewSensorAspectRatio();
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
    private boolean fullSensorPreviewActive;
    private boolean configuredFullSensorMode;

    CameraPreviewSessionController(Host host) {
        this.host = host;
    }

    boolean configurePreviewBufferSize(Size videoSize) {
        return configurePreviewBufferSize(videoSize, true);
    }

    boolean configurePreviewBufferSize(Size videoSize, boolean allowFullSensor) {
        SurfaceHolder holder = host.previewHolder();
        StreamConfigurationMap map = host.previewStreamMap();
        if (holder == null || map == null || videoSize == null) return false;
        Size[] previewSizes = map.getOutputSizes(SurfaceHolder.class);
        if (previewSizes == null || previewSizes.length == 0) return false;
        double videoRatio = (double) videoSize.getWidth() / videoSize.getHeight();
        boolean requestedFullSensor = allowFullSensor && host.isFullSensorFramingEnabled();
        double sensorRatio = host.previewSensorAspectRatio();
        Size best = null;
        fullSensorPreviewActive = false;

        if (requestedFullSensor && sensorRatio > 0d && Double.isFinite(sensorRatio)) {
            Size sensorCandidate = findBestPreviewSize(previewSizes, sensorRatio);
            if (sensorCandidate != null) {
                double candidateRatio = (double) sensorCandidate.getWidth()
                        / sensorCandidate.getHeight();
                double relativeDelta = Math.abs(candidateRatio - sensorRatio) / sensorRatio;
                if (relativeDelta <= 0.015d) {
                    best = sensorCandidate;
                    fullSensorPreviewActive = true;
                }
            }
        }
        if (best == null) best = findBestPreviewSize(previewSizes, videoRatio);
        if (best == null) {
            requestedPreviewBufferSize = null;
            previewBufferReady = false;
            fullSensorPreviewActive = false;
            return false;
        }

        configuredFullSensorMode = host.isFullSensorFramingEnabled();
        requestedPreviewBufferSize = best;
        android.graphics.Rect frame = holder.getSurfaceFrame();
        previewBufferReady = frame.width() == best.getWidth()
                && frame.height() == best.getHeight();
        if (!previewBufferReady) holder.setFixedSize(best.getWidth(), best.getHeight());
        return true;
    }

    private Size findBestPreviewSize(Size[] candidates, double targetRatio) {
        Size best = null;
        double bestRatioDelta = Double.MAX_VALUE;
        long bestArea = -1L;
        for (Size candidate : candidates) {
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
        return best;
    }

    boolean isBufferReady() {
        return previewBufferReady;
    }

    boolean isFullSensorPreviewActive() {
        return fullSensorPreviewActive;
    }

    boolean isConfiguredForRequestedMode() {
        return configuredFullSensorMode == host.isFullSensorFramingEnabled();
    }

    double getPreviewAspectRatio() {
        return requestedPreviewBufferSize == null ? 0d
                : (double) requestedPreviewBufferSize.getWidth()
                        / requestedPreviewBufferSize.getHeight();
    }

    void onPreviewSurfaceChanged(int width, int height) {
        if (requestedPreviewBufferSize == null) return;
        previewBufferReady = width == requestedPreviewBufferSize.getWidth()
                && height == requestedPreviewBufferSize.getHeight();
        if (previewBufferReady && host.previewDevice() != null && host.previewSession() == null
                && !host.isPreviewRecording()) startPreview();
    }

    void startPreview() {
        CameraDevice device = host.previewDevice();
        Surface surface = host.previewSurface();
        if (device == null || surface == null || !surface.isValid()
                || !previewBufferReady || host.previewSession() != null) return;
        try {
            final CameraDevice sessionDevice = device;
            CaptureRequest.Builder previewRequest =
                    sessionDevice.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW);
            previewRequest.addTarget(surface);
            List<Surface> outputs = new ArrayList<>();
            outputs.add(surface);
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
            host.onPreviewSessionStartFailed(device, host.previewContext().getString(
                    R.string.camera_preview_start_failed_format, e.getMessage()));
        }
    }

    void reset() {
        requestedPreviewBufferSize = null;
        previewBufferReady = false;
        fullSensorPreviewActive = false;
        configuredFullSensorMode = false;
    }
}
