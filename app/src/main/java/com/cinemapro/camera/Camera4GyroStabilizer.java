package com.cinemapro.camera;

import android.hardware.Sensor;
import android.hardware.SensorEvent;
import android.hardware.SensorEventListener;

import java.util.ArrayDeque;
import java.util.Iterator;

/**
 * Timestamp-aligned rotational stabilizer for Camera4.
 *
 * Integrates device gyroscope samples into orientation quaternions, smooths a reference
 * orientation, and produces a projective output-texture matrix for the GPU pipeline. This is
 * rotational EIS only; translation/parallax, rolling-shutter correction and OIS coordination
 * are not attempted here.
 */
public final class Camera4GyroStabilizer implements SensorEventListener {
    private static final int MAX_HISTORY = 512;
    private static final long MAX_SAMPLE_GAP_NS = 50_000_000L;
    private static final double SMOOTHING_SECONDS = 0.55;
    private static final double MAX_CORRECTION_RADIANS = 0.14;
    private static final float CROP_ZOOM = 1.10f;

    private static final float[] IDENTITY = {
            1f, 0f, 0f, 0f,
            0f, 1f, 0f, 0f,
            0f, 0f, 1f, 0f,
            0f, 0f, 0f, 1f
    };

    private final ArrayDeque<OrientationSample> history = new ArrayDeque<>();
    private boolean enabled;
    private boolean hasPreviousRate;
    private long lastSensorTimestampNs;
    private long lastFrameTimestampNs;
    private long synchronizedFrameCount;
    private long unsynchronizedFrameCount;
    private double previousRateX;
    private double previousRateY;
    private double previousRateZ;
    private double[] integratedOrientation = identityQuaternion();
    private double[] referenceOrientation;

    private float focalX;
    private float focalY;
    private float principalX;
    private float principalY;
    private int sensorOrientationDegrees;
    private boolean frontFacing;
    private final int frameWidth;
    private final int frameHeight;

    public Camera4GyroStabilizer(float[] intrinsics, int frameWidth, int frameHeight,
                                int sensorOrientationDegrees, boolean frontFacing) {
        if (intrinsics == null || intrinsics.length < 4
                || intrinsics[0] <= 0f || intrinsics[1] <= 0f) {
            throw new IllegalArgumentException("Valid camera intrinsics are required.");
        }
        if (frameWidth <= 0 || frameHeight <= 0) {
            throw new IllegalArgumentException("Frame dimensions must be positive.");
        }
        this.focalX = intrinsics[0];
        this.focalY = intrinsics[1];
        this.principalX = intrinsics[2];
        this.principalY = intrinsics[3];
        this.frameWidth = frameWidth;
        this.frameHeight = frameHeight;
        this.sensorOrientationDegrees = normalizeDegrees(sensorOrientationDegrees);
        this.frontFacing = frontFacing;
    }

    public synchronized void setEnabled(boolean enabled) {
        this.enabled = enabled;
        history.clear();
        integratedOrientation = identityQuaternion();
        referenceOrientation = null;
        lastSensorTimestampNs = 0L;
        lastFrameTimestampNs = 0L;
        synchronizedFrameCount = 0L;
        unsynchronizedFrameCount = 0L;
        hasPreviousRate = false;
    }

    public synchronized boolean isEnabled() {
        return enabled;
    }

    public synchronized boolean hasRecentSamples() {
        return !history.isEmpty() && lastSensorTimestampNs > 0L;
    }

    public synchronized long getSynchronizedFrameCount() {
        return synchronizedFrameCount;
    }

    public synchronized long getUnsynchronizedFrameCount() {
        return unsynchronizedFrameCount;
    }

    @Override
    public synchronized void onSensorChanged(SensorEvent event) {
        if (event.sensor.getType() != Sensor.TYPE_GYROSCOPE || event.values.length < 3) return;
        long timestampNs = event.timestamp;
        double rateX = event.values[0];
        double rateY = event.values[1];
        double rateZ = event.values[2];

        if (lastSensorTimestampNs > 0L && timestampNs > lastSensorTimestampNs) {
            long deltaNs = timestampNs - lastSensorTimestampNs;
            if (deltaNs > 0L && deltaNs <= 100_000_000L && hasPreviousRate) {
                double dt = deltaNs / 1_000_000_000.0;
                double averageX = (previousRateX + rateX) * 0.5;
                double averageY = (previousRateY + rateY) * 0.5;
                double averageZ = (previousRateZ + rateZ) * 0.5;
                integratedOrientation = integrate(integratedOrientation,
                        averageX, averageY, averageZ, dt);
            } else {
                // A long sensor gap breaks integration continuity. Restart the reference so
                // the first frame after a pause does not receive an arbitrary large warp.
                integratedOrientation = identityQuaternion();
                referenceOrientation = null;
                history.clear();
            }
        }

        lastSensorTimestampNs = timestampNs;
        previousRateX = rateX;
        previousRateY = rateY;
        previousRateZ = rateZ;
        hasPreviousRate = true;
        history.addLast(new OrientationSample(timestampNs, integratedOrientation.clone()));
        while (history.size() > MAX_HISTORY) history.removeFirst();
    }

    @Override public void onAccuracyChanged(Sensor sensor, int accuracy) { }

    /**
     * Returns a 4x4 column-major homography mapping output texture coordinates to source
     * texture coordinates. Returns identity when stabilization is disabled or timestamps are
     * not close enough to trustworthy gyro samples.
     */
    public synchronized float[] getTextureMatrix(long frameTimestampNs) {
        if (!enabled) return IDENTITY.clone();
        if (frameTimestampNs <= 0L || history.size() < 2) {
            unsynchronizedFrameCount++;
            return cropOnlyMatrix();
        }

        OrientationSample before = null;
        OrientationSample after = null;
        Iterator<OrientationSample> iterator = history.iterator();
        while (iterator.hasNext()) {
            OrientationSample sample = iterator.next();
            if (sample.timestampNs <= frameTimestampNs) before = sample;
            if (sample.timestampNs >= frameTimestampNs) {
                after = sample;
                break;
            }
        }
        if (before == null) {
            unsynchronizedFrameCount++;
            return cropOnlyMatrix();
        }
        long beforeDelta = frameTimestampNs - before.timestampNs;
        long afterDelta = after == null ? beforeDelta : after.timestampNs - frameTimestampNs;
        if (beforeDelta > MAX_SAMPLE_GAP_NS || afterDelta > MAX_SAMPLE_GAP_NS) {
            unsynchronizedFrameCount++;
            return cropOnlyMatrix();
        }

        double[] current = before.orientation.clone();
        if (after != null && after.timestampNs > before.timestampNs) {
            double amount = (double) beforeDelta / (after.timestampNs - before.timestampNs);
            current = slerp(before.orientation, after.orientation, amount);
        } else if (beforeDelta > 0L) {
            // Camera frames commonly arrive a few milliseconds after the newest sensor event.
            // Extrapolate only over this bounded interval using the most recent angular rate.
            double dt = beforeDelta / 1_000_000_000.0;
            current = integrate(current, previousRateX, previousRateY, previousRateZ, dt);
        }

        if (referenceOrientation == null || lastFrameTimestampNs <= 0L
                || frameTimestampNs <= lastFrameTimestampNs) {
            referenceOrientation = current.clone();
        } else {
            double frameDelta = Math.min(0.1,
                    (frameTimestampNs - lastFrameTimestampNs) / 1_000_000_000.0);
            double smoothing = 1.0 - Math.exp(-frameDelta / SMOOTHING_SECONDS);
            referenceOrientation = slerp(referenceOrientation, current, smoothing);
        }
        lastFrameTimestampNs = frameTimestampNs;
        synchronizedFrameCount++;

        // q maps device-local vectors into world orientation. qCurrent^-1 * qReference maps a
        // reference-view ray into the current camera view; that is the source coordinate needed
        // when rendering a stabilized frame.
        double[] relative = multiply(inverse(current), referenceOrientation);
        double[] mount = cameraMountQuaternion();
        double[] cameraRelative = multiply(multiply(inverse(mount), relative), mount);
        // Limit the correction so the fixed overscan crop retains valid source pixels even
        // on lenses with a long focal length. A wider focal ratio needs a smaller safe angle.
        double cropMargin = (1.0 - 1.0 / CROP_ZOOM) * 0.5;
        double safeHorizontal = Math.atan(cropMargin * frameWidth / focalX);
        double safeVertical = Math.atan(cropMargin * frameHeight / focalY);
        double safeAngle = Math.min(MAX_CORRECTION_RADIANS,
                Math.min(safeHorizontal, safeVertical));
        cameraRelative = clampRotation(cameraRelative, safeAngle);

        double[] rotation = quaternionToMatrix(cameraRelative);
        double[] k = {
                focalX, 0.0, principalX,
                0.0, focalY, principalY,
                0.0, 0.0, 1.0
        };
        double[] kInverse = {
                1.0 / focalX, 0.0, -principalX / focalX,
                0.0, 1.0 / focalY, -principalY / focalY,
                0.0, 0.0, 1.0
        };
        double[] homography = multiply3(multiply3(k, rotation), kInverse);

        // Convert pixel-space homography to normalized top-left-origin texture coordinates.
        double[] pixelToUv = {
                1.0 / frameWidth, 0.0, 0.0,
                0.0, 1.0 / frameHeight, 0.0,
                0.0, 0.0, 1.0
        };
        double[] uvToPixel = {
                frameWidth, 0.0, 0.0,
                0.0, frameHeight, 0.0,
                0.0, 0.0, 1.0
        };
        double[] normalized = multiply3(multiply3(pixelToUv, homography), uvToPixel);
        // Intrinsics use top-left-origin camera pixels, while GL textures use bottom-left
        // coordinates. Convert both the output ray and source sample through that basis.
        double[] glToImage = {
                1.0, 0.0, 0.0,
                0.0, -1.0, 1.0,
                0.0, 0.0, 1.0
        };
        normalized = multiply3(multiply3(glToImage, normalized), glToImage);
        double[] centeredZoom = {
                CROP_ZOOM, 0.0, (1.0 - CROP_ZOOM) * 0.5,
                0.0, CROP_ZOOM, (1.0 - CROP_ZOOM) * 0.5,
                0.0, 0.0, 1.0
        };
        normalized = multiply3(centeredZoom, normalized);

        return new float[]{
                (float) normalized[0], (float) normalized[3], 0f, (float) normalized[6],
                (float) normalized[1], (float) normalized[4], 0f, (float) normalized[7],
                0f, 0f, 1f, 0f,
                (float) normalized[2], (float) normalized[5], 0f, (float) normalized[8]
        };
    }

    private static float[] cropOnlyMatrix() {
        float offset = (1f - CROP_ZOOM) * 0.5f;
        return new float[]{
                CROP_ZOOM, 0f, 0f, 0f,
                0f, CROP_ZOOM, 0f, 0f,
                0f, 0f, 1f, 0f,
                offset, offset, 0f, 1f
        };
    }

    private double[] cameraMountQuaternion() {
        // Camera sensor orientation rotates the camera image relative to the device's natural
        // display axes. The front camera is mirrored by the preview path, not by sensor physics.
        double z = Math.toRadians(sensorOrientationDegrees) * 0.5;
        double[] aroundZ = {Math.cos(z), 0.0, 0.0, Math.sin(z)};
        if (!frontFacing) {
            double[] aroundX = {0.0, 1.0, 0.0, 0.0};
            return multiply(aroundZ, aroundX);
        }
        return aroundZ;
    }

    private static double[] integrate(double[] orientation, double x, double y, double z,
                                      double deltaSeconds) {
        double magnitude = Math.sqrt(x * x + y * y + z * z);
        if (magnitude < 1.0e-9) return orientation;
        double halfAngle = magnitude * deltaSeconds * 0.5;
        double scale = Math.sin(halfAngle) / magnitude;
        double[] delta = {
                Math.cos(halfAngle), x * scale, y * scale, z * scale
        };
        return normalize(multiply(orientation, delta));
    }

    private static double[] clampRotation(double[] quaternion, double maximumRadians) {
        double[] normalized = normalize(quaternion);
        // q and -q encode the same orientation. Canonicalize the sign so the clamp always
        // measures and applies the shortest angular correction.
        if (normalized[0] < 0.0) {
            normalized = new double[]{
                    -normalized[0], -normalized[1], -normalized[2], -normalized[3]
            };
        }
        double angle = 2.0 * Math.acos(Math.max(-1.0, Math.min(1.0, normalized[0])));
        if (angle <= maximumRadians || angle < 1.0e-9) return normalized;
        return slerp(identityQuaternion(), normalized, maximumRadians / angle);
    }

    private static double[] quaternionToMatrix(double[] q) {
        double w = q[0], x = q[1], y = q[2], z = q[3];
        return new double[]{
                1.0 - 2.0 * (y * y + z * z), 2.0 * (x * y - z * w), 2.0 * (x * z + y * w),
                2.0 * (x * y + z * w), 1.0 - 2.0 * (x * x + z * z), 2.0 * (y * z - x * w),
                2.0 * (x * z - y * w), 2.0 * (y * z + x * w), 1.0 - 2.0 * (x * x + y * y)
        };
    }

    private static double[] multiply3(double[] a, double[] b) {
        double[] result = new double[9];
        for (int row = 0; row < 3; row++) {
            for (int column = 0; column < 3; column++) {
                for (int k = 0; k < 3; k++) {
                    result[row * 3 + column] += a[row * 3 + k] * b[k * 3 + column];
                }
            }
        }
        return result;
    }

    private static double[] multiply(double[] a, double[] b) {
        return normalize(new double[]{
                a[0] * b[0] - a[1] * b[1] - a[2] * b[2] - a[3] * b[3],
                a[0] * b[1] + a[1] * b[0] + a[2] * b[3] - a[3] * b[2],
                a[0] * b[2] - a[1] * b[3] + a[2] * b[0] + a[3] * b[1],
                a[0] * b[3] + a[1] * b[2] - a[2] * b[1] + a[3] * b[0]
        });
    }

    private static double[] inverse(double[] q) {
        double[] n = normalize(q);
        return new double[]{n[0], -n[1], -n[2], -n[3]};
    }

    private static double[] normalize(double[] q) {
        double magnitude = Math.sqrt(q[0] * q[0] + q[1] * q[1]
                + q[2] * q[2] + q[3] * q[3]);
        if (magnitude < 1.0e-12) return identityQuaternion();
        return new double[]{q[0] / magnitude, q[1] / magnitude,
                q[2] / magnitude, q[3] / magnitude};
    }

    private static double[] slerp(double[] from, double[] to, double amount) {
        double[] a = normalize(from);
        double[] b = normalize(to);
        double dot = a[0] * b[0] + a[1] * b[1] + a[2] * b[2] + a[3] * b[3];
        if (dot < 0.0) {
            dot = -dot;
            b = new double[]{-b[0], -b[1], -b[2], -b[3]};
        }
        if (dot > 0.9995) {
            return normalize(new double[]{
                    a[0] + amount * (b[0] - a[0]), a[1] + amount * (b[1] - a[1]),
                    a[2] + amount * (b[2] - a[2]), a[3] + amount * (b[3] - a[3])
            });
        }
        double theta = Math.acos(Math.max(-1.0, Math.min(1.0, dot)));
        double sinTheta = Math.sin(theta);
        double left = Math.sin((1.0 - amount) * theta) / sinTheta;
        double right = Math.sin(amount * theta) / sinTheta;
        return normalize(new double[]{
                left * a[0] + right * b[0], left * a[1] + right * b[1],
                left * a[2] + right * b[2], left * a[3] + right * b[3]
        });
    }

    private static double[] identityQuaternion() {
        return new double[]{1.0, 0.0, 0.0, 0.0};
    }

    private static int normalizeDegrees(int degrees) {
        int normalized = degrees % 360;
        return normalized < 0 ? normalized + 360 : normalized;
    }

    private static final class OrientationSample {
        final long timestampNs;
        final double[] orientation;

        OrientationSample(long timestampNs, double[] orientation) {
            this.timestampNs = timestampNs;
            this.orientation = orientation;
        }
    }
}
