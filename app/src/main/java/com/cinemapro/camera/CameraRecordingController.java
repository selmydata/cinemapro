package com.cinemapro.camera;

import android.content.ContentValues;
import android.content.Context;
import android.hardware.camera2.CameraCaptureSession;
import android.hardware.camera2.CameraDevice;
import android.hardware.camera2.CaptureRequest;
import android.media.MediaRecorder;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.os.ParcelFileDescriptor;
import android.provider.MediaStore;
import android.util.Range;
import android.util.Size;
import android.view.Surface;

import java.io.File;
import java.io.IOException;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/** Owns MediaRecorder setup, recording sessions, finalization, and video publication. */
final class CameraRecordingController {
    interface Host {
        Context recordingContext();
        CameraDevice recordingDevice();
        CameraCaptureSession recordingSession();
        void setRecordingSession(CameraCaptureSession session);
        void setRecordingRequest(CaptureRequest.Builder request);
        void onRecordingSessionConfigureFailed();
        Surface recordingPreviewSurface();
        Surface recordingImageSurface();
        Size recordingSelectedSize();
        int recordingFrameRate();
        Range<Integer> recordingFrameRateRange();
        boolean isRecordingPreviewBufferReady();
        boolean isVideoModeStillSupported(Size size, int fps);
        boolean isCameraClosing();
        void applyRecordingSettings(CaptureRequest.Builder builder);
        int recordingOutputOrientation();
        int recommendedRecordingBitRate(Size size, int fps);
        void restartCameraPreview();
        void notifyRecordingCameraError(String message);
        void onVideoRecordingStarted();
        void onVideoRecordingStopped(String location);
    }

    private final Host host;
    private MediaRecorder recorder;
    private ParcelFileDescriptor outputDescriptor;
    private Uri outputUri;
    private File outputFile;
    private boolean recording;
    private boolean recordingStarting;

    CameraRecordingController(Host host) {
        this.host = host;
    }

    boolean isRecording() {
        return recording || recordingStarting;
    }

    boolean isRecordingActive() {
        return recording;
    }

    boolean isStarting() {
        return recordingStarting;
    }

    void startRecording(boolean withAudio) {
        CameraDevice device = host.recordingDevice();
        CameraCaptureSession currentSession = host.recordingSession();
        Size selectedSize = host.recordingSelectedSize();
        int selectedFps = host.recordingFrameRate();
        if (device == null || recording || recordingStarting || selectedSize == null
                || host.recordingFrameRateRange() == null
                || !host.isRecordingPreviewBufferReady() || currentSession == null) {
            host.notifyRecordingCameraError(
                    host.recordingContext().getString(R.string.camera_not_ready_recording));
            return;
        }
        if (!host.isVideoModeStillSupported(selectedSize, selectedFps)) {
            host.notifyRecordingCameraError(
                    host.recordingContext().getString(R.string.video_mode_not_supported));
            return;
        }

        Context context = host.recordingContext();
        recordingStarting = true;
        try {
            createOutputTarget();
            recorder = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S
                    ? new MediaRecorder(context) : new MediaRecorder();
            if (withAudio) recorder.setAudioSource(MediaRecorder.AudioSource.MIC);
            recorder.setVideoSource(MediaRecorder.VideoSource.SURFACE);
            recorder.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4);
            if (outputDescriptor != null) {
                recorder.setOutputFile(outputDescriptor.getFileDescriptor());
            } else {
                recorder.setOutputFile(outputFile.getAbsolutePath());
            }
            recorder.setVideoEncoder(MediaRecorder.VideoEncoder.H264);
            if (withAudio) {
                recorder.setAudioEncoder(MediaRecorder.AudioEncoder.AAC);
                recorder.setAudioEncodingBitRate(128000);
                recorder.setAudioSamplingRate(44100);
                recorder.setAudioChannels(1);
            }
            recorder.setOnErrorListener((mediaRecorder, what, extra) -> {
                failRecording(context.getString(R.string.recorder_error_format, what, extra));
            });
            recorder.setOnInfoListener((mediaRecorder, what, extra) -> {
                if (what == MediaRecorder.MEDIA_RECORDER_INFO_MAX_DURATION_REACHED
                        || what == MediaRecorder.MEDIA_RECORDER_INFO_MAX_FILESIZE_REACHED) {
                    stopRecording();
                }
            });
            recorder.setVideoSize(selectedSize.getWidth(), selectedSize.getHeight());
            recorder.setVideoFrameRate(selectedFps);
            recorder.setVideoEncodingBitRate(host.recommendedRecordingBitRate(selectedSize, selectedFps));
            recorder.setOrientationHint(host.recordingOutputOrientation());
            recorder.prepare();

            Surface recorderSurface = recorder.getSurface();
            currentSession = host.recordingSession();
            if (currentSession != null) {
                try { currentSession.stopRepeating(); } catch (Exception ignored) { }
                currentSession.close();
                host.setRecordingSession(null);
                host.setRecordingRequest(null);
            }

            List<Surface> recordingOutputs = new ArrayList<>();
            recordingOutputs.add(host.recordingPreviewSurface());
            recordingOutputs.add(recorderSurface);
            Surface imageSurface = host.recordingImageSurface();
            if (imageSurface != null) recordingOutputs.add(imageSurface);
            device.createCaptureSession(recordingOutputs, new CameraCaptureSession.StateCallback() {
                @Override public void onConfigured(CameraCaptureSession configured) {
                    if (host.recordingDevice() == null || recorder == null) {
                        configured.close();
                        failRecording(context.getString(R.string.camera_closed_before_recording));
                        return;
                    }
                    try {
                        host.setRecordingSession(configured);
                        CameraDevice activeDevice = host.recordingDevice();
                        CaptureRequest.Builder recordRequest =
                                activeDevice.createCaptureRequest(CameraDevice.TEMPLATE_RECORD);
                        recordRequest.addTarget(host.recordingPreviewSurface());
                        recordRequest.addTarget(recorderSurface);
                        host.setRecordingRequest(recordRequest);
                        host.applyRecordingSettings(recordRequest);
                        configured.setRepeatingRequest(recordRequest.build(), null, null);
                        recorder.start();
                        recordingStarting = false;
                        recording = true;
                        host.onVideoRecordingStarted();
                    } catch (Exception e) {
                        failRecording(context.getString(
                                R.string.recorder_start_failed_format, e.getMessage()));
                    }
                }

                @Override public void onConfigureFailed(CameraCaptureSession failed) {
                    failed.close();
                    host.onRecordingSessionConfigureFailed();
                    failRecording(context.getString(R.string.recording_session_config_failed));
                }
            }, null);
        } catch (Exception e) {
            failRecording(context.getString(R.string.recording_setup_failed_format, e.getMessage()));
        }
    }

    void stopRecording() {
        stopRecordingInternal(true);
    }

    void close() {
        stopRecordingInternal(false);
    }

    private void stopRecordingInternal(boolean restartPreview) {
        if (!recording && !recordingStarting) return;
        boolean saved = false;
        String failure = null;
        CameraCaptureSession session = host.recordingSession();
        try {
            if (session != null) {
                try { session.stopRepeating(); } catch (Exception ignored) { }
            }
            if (recorder != null && recording) {
                recorder.stop();
                saved = true;
            }
        } catch (Exception e) {
            saved = hasOutputData();
            failure = host.recordingContext().getString(
                    R.string.recording_finalize_failed_format, e.getMessage())
                    + (saved ? " " + host.recordingContext().getString(R.string.partial_file_warning) : "");
        }
        String location = saved ? outputLocation() : null;
        releaseRecorder();
        publishOutput(saved);
        recording = false;
        recordingStarting = false;
        if (session != null) {
            session.close();
            host.setRecordingSession(null);
        }
        host.setRecordingRequest(null);
        clearOutputReferences();
        if (failure != null) host.notifyRecordingCameraError(failure);
        host.onVideoRecordingStopped(location);
        if (restartPreview && !host.isCameraClosing()) {
            CameraDevice device = host.recordingDevice();
            Surface preview = host.recordingPreviewSurface();
            if (device != null && preview != null && preview.isValid()) {
                host.restartCameraPreview();
            }
        }
    }

    private void failRecording(String message) {
        if (!recording && !recordingStarting) return;
        boolean saved = false;
        if (recording && recorder != null) {
            try {
                recorder.stop();
                saved = true;
            } catch (Exception ignored) {
                saved = hasOutputData();
                if (saved) message += " " + host.recordingContext().getString(R.string.partial_file_warning);
            }
        }
        String location = saved ? outputLocation() : null;
        releaseRecorder();
        publishOutput(saved);
        recording = false;
        recordingStarting = false;
        CameraCaptureSession session = host.recordingSession();
        if (session != null) {
            session.close();
            host.setRecordingSession(null);
        }
        host.setRecordingRequest(null);
        clearOutputReferences();
        host.notifyRecordingCameraError(message);
        host.onVideoRecordingStopped(location);
        if (!host.isCameraClosing()) {
            CameraDevice device = host.recordingDevice();
            Surface preview = host.recordingPreviewSurface();
            if (device != null && preview != null && preview.isValid()) {
                host.restartCameraPreview();
            }
        }
    }

    private boolean hasOutputData() {
        try {
            if (outputFile != null) return outputFile.exists() && outputFile.length() > 0L;
            return outputDescriptor != null && outputDescriptor.getStatSize() > 0L;
        } catch (Exception ignored) {
            return false;
        }
    }

    private void createOutputTarget() throws IOException {
        Context context = host.recordingContext();
        String fileName = "CinemaPro_" +
                new SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(new Date()) + ".mp4";
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ContentValues values = new ContentValues();
            values.put(MediaStore.Video.Media.DISPLAY_NAME, fileName);
            values.put(MediaStore.Video.Media.MIME_TYPE, "video/mp4");
            values.put(MediaStore.Video.Media.RELATIVE_PATH,
                    Environment.DIRECTORY_MOVIES + "/CinemaPro");
            values.put(MediaStore.Video.Media.IS_PENDING, 1);
            outputUri = context.getContentResolver().insert(
                    MediaStore.Video.Media.EXTERNAL_CONTENT_URI, values);
            if (outputUri == null) {
                throw new IOException(context.getString(R.string.media_store_video_create_failed));
            }
            outputDescriptor = context.getContentResolver().openFileDescriptor(outputUri, "w");
            if (outputDescriptor == null) {
                throw new IOException(context.getString(R.string.media_store_video_open_failed));
            }
        } else {
            File directory = new File(context.getExternalFilesDir(Environment.DIRECTORY_MOVIES),
                    "CinemaPro");
            if (!directory.exists() && !directory.mkdirs()) {
                throw new IOException(context.getString(R.string.camera_movies_dir_failed));
            }
            outputFile = new File(directory, fileName);
        }
    }

    private void publishOutput(boolean success) {
        Context context = host.recordingContext();
        if (outputUri != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            if (success) {
                ContentValues values = new ContentValues();
                values.put(MediaStore.Video.Media.IS_PENDING, 0);
                context.getContentResolver().update(outputUri, values, null, null);
            } else {
                context.getContentResolver().delete(outputUri, null, null);
            }
        } else if (outputFile != null) {
            if (success) {
                android.media.MediaScannerConnection.scanFile(context,
                        new String[]{outputFile.getAbsolutePath()}, new String[]{"video/mp4"}, null);
            } else {
                //noinspection ResultOfMethodCallIgnored
                outputFile.delete();
            }
        }
    }

    private String outputLocation() {
        if (outputUri != null) return outputUri.toString();
        return outputFile == null ? null : outputFile.getAbsolutePath();
    }

    private void releaseRecorder() {
        if (recorder != null) {
            try { recorder.reset(); } catch (Exception ignored) { }
            try { recorder.release(); } catch (Exception ignored) { }
            recorder = null;
        }
        if (outputDescriptor != null) {
            try { outputDescriptor.close(); } catch (IOException ignored) { }
            outputDescriptor = null;
        }
    }

    private void clearOutputReferences() {
        outputUri = null;
        outputFile = null;
    }
}
