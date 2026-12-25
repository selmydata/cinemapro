# Camera Discovery — Architecture and Interpretation

[![Camera2](https://img.shields.io/badge/API-Camera2-222222?style=flat-square&logo=android)](https://developer.android.com/media/camera/camera2)
[![API 28+](https://img.shields.io/badge/Physical%20routing-API%2028%2B-blue?style=flat-square&logo=android)](https://developer.android.com/reference/android/hardware/camera2/params/OutputConfiguration)

## Why discovery is a separate layer

OEM camera stacks do not always expose a one-to-one relationship between sensor modules, HAL camera devices, and the camera IDs visible to ordinary applications. A HAL dump can contain internal or physical device entries that are not independently available through the public Camera2 ID list.

For that reason, a camera registry must be built from framework-visible information and must preserve the relationship between a logical camera and its physical members. It must not equate a HAL device count with the number of independently openable lenses.

## Required model

A future shared Camera Discovery Layer should represent:

- **Framework camera ID:** an ID returned by `CameraManager.getCameraIdList()`.
- **Logical parent ID:** the framework ID that can be opened to configure a session for a logical multi-camera.
- **Physical member ID:** an ID returned by `CameraCharacteristics.getPhysicalCameraIds()` for the logical parent.
- **Characteristics:** lens facing, focal lengths, apertures, sensor pixel array, physical sensor dimensions, active array, hardware level, capabilities, and synchronization type where present.
- **Output capability:** format-specific sizes, preview/video output sizes, and advertised AE target FPS ranges.
- **Access result:** independent open result for framework IDs, plus physical output configuration and image-delivery result for logical-camera members.

Camera2 and the planned Camera4 engine should consume the same discovery model. Each engine may have different session and processing implementations, but should not independently invent lens identity or physical membership.

## Logical multi-camera routing

On Android 9.0 (API 28) and above, an app can request that an output stream be associated with a physical camera by setting a physical camera ID on an `OutputConfiguration`. The output is still configured through a session created from the logical camera device.

The expected sequence is:

1. Open the logical parent camera ID.
2. Create a supported output surface.
3. Create an `OutputConfiguration` for that surface.
4. Call `setPhysicalCameraId(physicalId)` on the output configuration.
5. Configure the capture session on the logical camera device.
6. Submit a repeating request targeting the output surface.
7. Confirm that an image is delivered.

A successful call to `getPhysicalCameraIds()` is discovery evidence, not proof that a particular output size, format, or physical route will work. A successful independent open of another camera ID is a separate test and must be reported separately. The diagnostics utility also records `getOutputMinFrameDuration()` per MediaRecorder size and the sizes/ranges exposed by `getHighSpeedVideoSizes()` and `getHighSpeedVideoFpsRangesFor(size)`. These are advertised limits, not proof of sustained recording performance.

## Interpretation rules

- Only IDs returned by `getCameraIdList()` are classified as framework-visible IDs for independent-open testing.
- IDs returned by `getPhysicalCameraIds()` are classified as logical-camera members. Do not append them to the independent lens list just because they appear in the set.
- Physical routing is supported only on API 28+ and remains subject to device implementation and stream-combination constraints.
- A logical camera may use approximate sensor synchronization. Do not imply frame-perfect synchronization unless the platform reports and the implementation validates it.
- Zoom ratio or crop-based switching is not equivalent to selecting a specific physical sensor.
- An advertised frame-rate range is not proof that a selected output size can sustain that rate during recording. Test the actual stream and encoder path separately.

## Diagnostic observations

A previous HONOR X6 HAL dump contained five HAL device entries and a logical-camera relationship in which logical ID `4` reported physical IDs `0` and `2`. That observation is a HAL-level topology clue only. The diagnostic app must still query the app-visible Camera2 list and test the logical-parent route on the device. It must not assume those physical IDs are independently openable or even exposed to an ordinary app.

## Limits

Camera2 diagnostics cannot bypass vendor HAL policy, hidden-camera restrictions, missing stream combinations, sensor privacy controls, concurrent-camera limitations, or hardware encoder limits. It is an observation and validation tool, not a mechanism for unlocking unavailable hardware features.
