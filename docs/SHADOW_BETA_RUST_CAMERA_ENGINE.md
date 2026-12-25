# Shadow Beta — Rust Camera Engine

## Scope

`shadow-beta` introduces the first native Rust camera-engine layer inside Cinema Pro. It is an opt-in backend foundation, not a replacement of the working Java Camera2 controller yet.

The existing `CameraController` remains the stable/default camera path. No camera switching, recording, or UI flow is redirected to Rust in this first milestone.

## Current native milestone

The Rust `cdylib` is loaded through `NativeCameraEngine`, a small Java/JNI boundary. Its first operation uses Android's NDK Camera2 API to enumerate NDK-visible camera IDs and inspect logical multi-camera membership with `ACameraMetadata_isLogicalMultiCamera`.

The returned JSON differentiates:
- NDK-visible camera IDs;
- logical multi-camera devices;
- physical camera IDs reported as members of each logical camera;
- metadata query status for each enumerated device.

Physical member IDs are not represented as independently openable cameras.

## Important access limitation

`ACameraManager_getCameraIdList()` is not a hidden-camera bypass. Android's NDK documentation explicitly says its result may be a subset of the Java SDK `CameraManager.getCameraIdList()` result on devices with legacy camera hardware.

The native backend is being introduced for its lower-level capture/session APIs and physical-output routing support, not on the assumption that NDK enumeration automatically reveals hidden HAL IDs.

The next native milestones are:
1. Open a framework-visible logical camera through `ACameraManager_openCamera`.
2. Create a preview session from a Java-provided `Surface`/`ANativeWindow`.
3. Add a physical output using `ACaptureSessionPhysicalOutput_create` for an advertised physical member.
4. Validate preview and session teardown on the HONOR X6.
5. Add recording and still capture only after preview/session ownership is stable.

## Android/API compatibility

The raw NDK bindings are built against Android NDK `27.3.13750724` with API 29 as the native platform floor. The application itself retains its Java-side minimum SDK of 26. `NativeCameraEngine` refuses to load the native library below API 29; the Java Camera2 path remains available.

The initial CI packages ARM64 and x86_64 libraries. Other ABIs continue to use the Java implementation until native binaries are added for them.

## Build locally

Requirements:
- JDK 17;
- Android SDK platform 35 and Build Tools 35.0.0;
- Android NDK 27.3.13750724;
- Rust stable with `aarch64-linux-android` and `x86_64-linux-android` targets;
- `cargo-ndk`.

From the repository root:

```sh
rustup target add aarch64-linux-android x86_64-linux-android
cargo install cargo-ndk --locked
cd app/src/main/rust && cargo ndk -t arm64-v8a -t x86_64 --platform 29 -o ../jniLibs build --release && cd ../../..
gradle --no-daemon assembleDebug
```

The generated .so files are build outputs under `app/src/main/jniLibs/`; do not commit generated binaries.

## Status

- [x] Rust crate and JNI boundary
- [x] NDK camera inventory and logical/physical topology query
- [x] Java-side API-level/load guard and Camera2 fallback
- [x] Host-side JSON serialization tests
- [ ] Native CI verified on GitHub Actions
- [ ] Physical-output preview tested on HONOR X6
- [ ] Native recording and still capture
- [ ] Engine selector / production integration
