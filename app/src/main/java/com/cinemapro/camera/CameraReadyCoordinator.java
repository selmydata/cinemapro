package com.cinemapro.camera;

/** Applies saved mode and manual-control state after a Camera2 session becomes ready. */
final class CameraReadyCoordinator {
    interface Host {
        void setCameraReadyStatus();
        void adjustPreviewBounds();
        void updateCameraReadouts();
    }

    private final VideoModeController videoModes;
    private final ExposureControlController exposure;
    private final CameraSessionController cameraSession;
    private final Host host;

    CameraReadyCoordinator(VideoModeController videoModes, ExposureControlController exposure,
            CameraSessionController cameraSession, Host host) {
        this.videoModes = videoModes;
        this.exposure = exposure;
        this.cameraSession = cameraSession;
        this.host = host;
    }

    void onCameraSessionReady() {
        if (videoModes.restoreDeferredLensIfNeeded()) return;
        host.setCameraReadyStatus();
        videoModes.configureInitialVideoModeIfNeeded();
        videoModes.syncFromCamera();
        host.adjustPreviewBounds();
        exposure.applyExposureControls();
        exposure.applyWhiteBalance();
        videoModes.applyLook();
        exposure.applyFocusControl();
        exposure.applyExposureCompensation();
        exposure.applyAeLock();
        host.updateCameraReadouts();
        cameraSession.startPendingRecordingIfReady();
    }
}
