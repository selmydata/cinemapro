# Camera2 Diagnostics

[![Android](https://img.shields.io/badge/Android-8.0%2B-3DDC84?style=flat-square&logo=android&logoColor=white)](https://www.android.com/)
[![Camera2](https://img.shields.io/badge/API-Camera2-222222?style=flat-square&logo=android)](https://developer.android.com/media/camera/camera2)
[![Experimental](https://img.shields.io/badge/Build-Experimental-orange?style=flat-square&logo=android)](../../README.md)

A small Android diagnostic application for inspecting camera capabilities available to ordinary third-party applications.

The utility uses Android's standard Camera2 API. It does not use root access, vendor-private interfaces, or a modified HAL.

## Requirements

- Android 8.0 (API 26) and above.
- A Camera2-compatible device.
- Camera permission granted by the user.
- Physical-camera output routing tests require Android 9.0 (API 28) or later and a device that advertises a logical multi-camera relationship.

Some phones may not expose some sensors or features to third-party applications. Results depend on the camera hardware, vendor implementation, Android version, and active camera policy.

## What it reports

- IDs returned by `CameraManager.getCameraIdList()`.
- Lens facing, focal lengths, apertures, sensor array and physical sensor size.
- Camera2 hardware level and advertised capabilities.
- Logical-camera physical IDs and synchronization type.
- JPEG, YUV, preview-surface, and MediaRecorder output sizes where advertised.
- AE target FPS ranges, per-size minimum video frame durations, and constrained high-speed FPS combinations.
- Whether each framework-visible camera ID can be opened independently.
- Whether a physical output routed through a logical parent can be configured and deliver an image.

## Run a test

1. Install the debug APK built by the [dedicated workflow](https://github.com/selmydata/cinemapro/actions/workflows/camera2-diagnostics.yml).
2. Open **Camera2 Diagnostics** and grant camera permission.
3. Select **Scan Camera2 devices** to generate the initial report.
4. Run **Test independent camera opens**.
5. Run **Test logical physical routes** on Android 9.0+.
6. Use **Share report** to send the results as plain text.

Run the tests with other camera applications closed. Camera contention can cause a valid camera ID to fail an open attempt.

## Build

From the repository root:

```sh
gradle --no-daemon -p tools/camera2-diagnostics :app:assembleDebug
```

The APK is written to:

`tools/camera2-diagnostics/app/build/outputs/apk/debug/app-debug.apk`

## Interpreting physical-camera results

A physical ID reported by a logical camera is not automatically an independently openable camera ID. The utility deliberately lists two separate results:

- **Independent open:** attempts `CameraManager.openCamera()` using an ID returned by `getCameraIdList()`.
- **Physical output route:** opens the logical parent and uses `OutputConfiguration.setPhysicalCameraId()` for the member ID, then waits for an image.

A physical route is reported as successful only when an image is delivered. Session-configuration success without a delivered frame is not counted as a complete route test.

## Report checklist

When sharing a report, include the device model, Android version, whether another camera app was running, and whether camera permission or privacy controls were changed during testing.
