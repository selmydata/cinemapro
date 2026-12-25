# Auxiliary camera access investigation

## Scope

This work targets the existing Cinema Pro Camera2 pipeline and the production lens selector. It is not a Camera4 Engine feature.

The current controller already obtains lens candidates from `CameraManager.getCameraIdList()`, displays their metadata in the lens selector, and attempts to switch to the selected ID. This investigation tests whether HONOR's camera service exposes additional IDs when the caller uses an allowed package identity.

## Identity probe build

The temporary Gradle variant `camera2TestIdentityAuxProbe` sets the application ID to:

`com.camera2.test.all.id`

Build it with:

```sh
gradle --no-daemon assembleCamera2TestIdentityAuxProbe
```

The APK is expected at:

`app/build/outputs/apk/camera2TestIdentity/auxProbe/app-camera2TestIdentity-auxProbe.apk`

The probe is debug-signed. Its package name matches the BSG Camera2 Test All ID variant, but its signing certificate is not the same. A failed result therefore does not rule out an OEM check involving signing identity or other application metadata.

## Device test procedure

1. Save the Camera2 Test report outside the app before proceeding.
2. Uninstall the existing BSG Camera2 Test All ID app. Android cannot install this probe beside it because both use the same application ID.
3. Install the probe APK and grant camera permission.
4. Open Cinema Pro and inspect the **LENS** selector. Record the number of listed IDs and their metadata.
5. Attempt to switch to IDs 2 and 3 individually. Confirm that preview starts and the app reports the selected lens.
6. Record a short clip on each candidate that opens successfully. Confirm the file is saved and playable.
7. Uninstall the probe and reinstall the original Camera2 Test app if needed.

## Interpretation

- If the probe lists five IDs and can open IDs 2 and/or 3, package identity is a strong candidate explanation. The next step is to find a production-compatible identity or a vendor-supported access route without silently changing Cinema Pro's established package ID.
- If it lists only two IDs, the package name alone is insufficient. Investigate the original BSG APK's signing identity, target SDK, manifest metadata, and any app-specific vendor integration before attempting hidden APIs.
- If an ID is listed but cannot open, retain the error and metadata. Enumeration does not prove that the HAL permits an application to stream from that camera.
- If a camera opens but has no compatible MediaRecorder output, it is not yet usable in Cinema Pro's current video pipeline. Evaluate its advertised output formats and encoder-compatible configurations separately.

## Production identity

The production application ID remains `com.cinemasel.pro`. The existing debug/nightly identity remains unchanged. Do not change either to the probe package: changing the production application ID would prevent normal in-place updates for existing installations.
