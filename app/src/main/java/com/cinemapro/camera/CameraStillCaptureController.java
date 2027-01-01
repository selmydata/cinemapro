package com.cinemapro.camera;

import android.content.ContentValues;
import android.content.Context;
import android.graphics.ImageFormat;
import android.hardware.camera2.CameraCaptureSession;
import android.hardware.camera2.CameraCharacteristics;
import android.hardware.camera2.CameraDevice;
import android.hardware.camera2.CaptureRequest;
import android.media.Image;
import android.media.ImageReader;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.os.Handler;
import android.os.HandlerThread;
import android.provider.MediaStore;
import android.util.Size;
import android.view.Surface;

import java.io.File;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/** Owns JPEG stream setup, still/video-snapshot capture, and image persistence. */
final class CameraStillCaptureController {
    interface Host {
        Context captureContext();
        android.hardware.camera2.params.StreamConfigurationMap captureStreamMap();
        CameraDevice captureDevice();
        CameraCharacteristics captureCharacteristics();
        CameraCaptureSession captureSession();
        void setCaptureSession(CameraCaptureSession session);
        CaptureRequest.Builder captureRequest();
        void setCaptureRequest(CaptureRequest.Builder request);
        boolean captureIsRecording();
        boolean captureIsRecordingStarting();
        boolean captureIsManualFocus();
        void applyCaptureSettings(CaptureRequest.Builder builder);
        int captureOutputOrientation();
        void notifyCaptureCameraError(String message);
        void onCapturedImage(String location);
        void onCaptureImageError(String message);
    }

    private final Host host;
    private ImageReader imageReader;
    private HandlerThread imageThread;
    private Handler imageHandler;
    private Uri imageOutputUri;
    private File imageOutputFile;
    private boolean imageCaptureInFlight;

    CameraStillCaptureController(Host host) {
        this.host = host;
    }

    void start() {
        if (imageThread != null) return;
        imageThread = new HandlerThread("CinemaProImageCapture");
        imageThread.start();
        imageHandler = new Handler(imageThread.getLooper());
    }

    Surface surface() {
        return imageReader == null ? null : imageReader.getSurface();
    }

    void createImageReader(Size reference) {
        android.hardware.camera2.params.StreamConfigurationMap streamMap = host.captureStreamMap();
        if (streamMap == null) return;
        Size[] jpegSizes = streamMap.getOutputSizes(ImageFormat.JPEG);
        if (jpegSizes == null || jpegSizes.length == 0) return;
        if (imageReader != null) {
            imageReader.close();
            imageReader = null;
        }

        double targetRatio = reference == null ? 16d / 9d
                : (double) reference.getWidth() / reference.getHeight();
        Size chosen = null;
        double bestRatioDelta = Double.MAX_VALUE;
        long bestArea = -1L;
        for (Size candidate : jpegSizes) {
            // A 1080p-or-smaller JPEG stream is more likely to coexist with
            // preview + MediaRecorder in a video-snapshot capture session.
            if (candidate.getWidth() > 1920 || candidate.getHeight() > 1080) continue;
            double ratio = (double) candidate.getWidth() / candidate.getHeight();
            double ratioDelta = Math.abs(ratio - targetRatio);
            long area = (long) candidate.getWidth() * candidate.getHeight();
            if (ratioDelta < bestRatioDelta - 0.0001
                    || (Math.abs(ratioDelta - bestRatioDelta) <= 0.0001 && area > bestArea)) {
                chosen = candidate;
                bestRatioDelta = ratioDelta;
                bestArea = area;
            }
        }
        if (chosen == null) {
            chosen = jpegSizes[0];
            for (Size candidate : jpegSizes) {
                if ((long) candidate.getWidth() * candidate.getHeight()
                        < (long) chosen.getWidth() * chosen.getHeight()) chosen = candidate;
            }
        }

        start();
        imageReader = ImageReader.newInstance(chosen.getWidth(), chosen.getHeight(),
                ImageFormat.JPEG, 2);
        imageReader.setOnImageAvailableListener(this::onImageAvailable, imageHandler);
    }

    void recreateImageReader(Size size) {
        createImageReader(size);
    }

    void captureStill() {
        CameraDevice device = host.captureDevice();
        CameraCaptureSession session = host.captureSession();
        if (device == null || session == null || imageReader == null || imageCaptureInFlight
                || host.captureIsRecordingStarting()) {
            notifyImageError(host.captureContext().getString(R.string.frame_grab_busy));
            return;
        }
        Context context = host.captureContext();
        try {
            createImageOutputTarget();
            boolean videoSnapshot = host.captureIsRecording();
            CaptureRequest.Builder still = device.createCaptureRequest(videoSnapshot
                    ? CameraDevice.TEMPLATE_VIDEO_SNAPSHOT
                    : CameraDevice.TEMPLATE_STILL_CAPTURE);
            still.addTarget(imageReader.getSurface());
            host.applyCaptureSettings(still);
            still.set(CaptureRequest.JPEG_ORIENTATION, host.captureOutputOrientation());
            if (videoSnapshot) {
                still.set(CaptureRequest.CONTROL_CAPTURE_INTENT,
                        CaptureRequest.CONTROL_CAPTURE_INTENT_VIDEO_SNAPSHOT);
            } else if (!host.captureIsManualFocus()) {
                CameraCharacteristics characteristics = host.captureCharacteristics();
                int[] afModes = characteristics == null ? null
                        : characteristics.get(CameraCharacteristics.CONTROL_AF_AVAILABLE_MODES);
                if (afModes != null) {
                    for (int mode : afModes) {
                        if (mode == CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE) {
                            still.set(CaptureRequest.CONTROL_AF_MODE, mode);
                            break;
                        }
                    }
                }
            }

            imageCaptureInFlight = true;
            session.capture(still.build(), new CameraCaptureSession.CaptureCallback() {
                @Override public void onCaptureCompleted(CameraCaptureSession activeSession,
                        CaptureRequest request, android.hardware.camera2.TotalCaptureResult result) {
                    if (!videoSnapshot) restorePreviewRequest();
                }

                @Override public void onCaptureFailed(CameraCaptureSession activeSession,
                        CaptureRequest request, android.hardware.camera2.CaptureFailure failure) {
                    failImageCapture(context.getString(R.string.frame_grab_failed));
                    if (!videoSnapshot) restorePreviewRequest();
                }
            }, imageHandler);
        } catch (Exception e) {
            failImageCapture(context.getString(R.string.frame_grab_failed_format, e.getMessage()));
        }
    }

    private void restorePreviewRequest() {
        CameraCaptureSession session = host.captureSession();
        CaptureRequest.Builder request = host.captureRequest();
        if (session == null || request == null) return;
        try {
            host.applyCaptureSettings(request);
            session.setRepeatingRequest(request.build(), null, imageHandler);
        } catch (Exception e) {
            host.notifyCaptureCameraError(host.captureContext().getString(
                    R.string.preview_restore_failed_format, e.getMessage()));
        }
    }

    private void createImageOutputTarget() throws IOException {
        Context context = host.captureContext();
        String fileName = "CinemaPro_Grab_" +
                new SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(new Date()) + ".jpg";
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ContentValues values = new ContentValues();
            values.put(MediaStore.Images.Media.DISPLAY_NAME, fileName);
            values.put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg");
            values.put(MediaStore.Images.Media.RELATIVE_PATH,
                    Environment.DIRECTORY_PICTURES + "/CinemaPro");
            values.put(MediaStore.Images.Media.IS_PENDING, 1);
            imageOutputUri = context.getContentResolver().insert(
                    MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values);
            if (imageOutputUri == null) {
                throw new IOException(context.getString(R.string.media_store_image_create_failed));
            }
        } else {
            File directory = new File(context.getExternalFilesDir(Environment.DIRECTORY_PICTURES),
                    "CinemaPro");
            if (!directory.exists() && !directory.mkdirs()) {
                throw new IOException(context.getString(R.string.camera_images_dir_failed));
            }
            imageOutputFile = new File(directory, fileName);
        }
    }

    private void onImageAvailable(ImageReader reader) {
        Image image = null;
        try {
            image = reader.acquireNextImage();
            if (image == null) return;
            ByteBuffer buffer = image.getPlanes()[0].getBuffer();
            byte[] bytes = new byte[buffer.remaining()];
            buffer.get(bytes);
            saveCapturedImage(bytes);
        } catch (Exception e) {
            failImageCapture(host.captureContext().getString(
                    R.string.frame_grab_save_failed_format, e.getMessage()));
        } finally {
            if (image != null) image.close();
        }
    }

    private void saveCapturedImage(byte[] bytes) throws IOException {
        Context context = host.captureContext();
        String location;
        if (imageOutputUri != null) {
            try (OutputStream output = context.getContentResolver().openOutputStream(imageOutputUri, "w")) {
                if (output == null) {
                    throw new IOException(context.getString(R.string.media_store_image_open_failed));
                }
                output.write(bytes);
                output.flush();
            }
            ContentValues values = new ContentValues();
            values.put(MediaStore.Images.Media.IS_PENDING, 0);
            context.getContentResolver().update(imageOutputUri, values, null, null);
            location = imageOutputUri.toString();
        } else if (imageOutputFile != null) {
            try (OutputStream output = new java.io.FileOutputStream(imageOutputFile)) {
                output.write(bytes);
                output.flush();
            }
            android.media.MediaScannerConnection.scanFile(context,
                    new String[]{imageOutputFile.getAbsolutePath()}, new String[]{"image/jpeg"}, null);
            location = imageOutputFile.getAbsolutePath();
        } else {
            throw new IOException(context.getString(R.string.media_store_image_uninitialized));
        }

        imageCaptureInFlight = false;
        imageOutputUri = null;
        imageOutputFile = null;
        host.onCapturedImage(location);
    }

    private void failImageCapture(String message) {
        imageCaptureInFlight = false;
        Context context = host.captureContext();
        if (imageOutputUri != null) {
            try { context.getContentResolver().delete(imageOutputUri, null, null); }
            catch (Exception ignored) { }
        }
        if (imageOutputFile != null) {
            //noinspection ResultOfMethodCallIgnored
            imageOutputFile.delete();
        }
        imageOutputUri = null;
        imageOutputFile = null;
        notifyImageError(message);
    }

    private void notifyImageError(String message) {
        host.onCaptureImageError(message);
    }

    void close(String cancellationMessage) {
        if (imageReader != null) {
            imageReader.close();
            imageReader = null;
        }
        if (imageThread != null) {
            imageThread.quitSafely();
            imageThread = null;
            imageHandler = null;
        }
        if (imageCaptureInFlight) failImageCapture(cancellationMessage);
    }
}
