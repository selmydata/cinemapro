# Camera4 engine architecture

## Objective

Camera4 is a parallel, experimental capture engine. It must not replace or silently mutate the stable Camera2 engine. Users can choose the engine explicitly, and each engine owns an independent backend and camera-session lifecycle.

## Engine separation

- `Camera2Engine` remains the stable/default engine and continues to use the original `CameraController` capture and recording path.
- `Camera4Engine` owns a dedicated `Camera4Backend`.
- `Camera4Backend` owns its own `CameraDevice`, `CameraCaptureSession`, GPU pipeline and recording lifecycle.
- The existing `CameraController` is reused only as a capability/settings and still-image helper for Camera4. Its external-capture initialization does not open a camera device or capture session.
- The persisted engine selector cannot be changed while recording. An explicitly selected engine that fails to open reports the error; there is no silent fallback.

## GPU frame pipeline

`Camera4GpuFramePipeline` is a Camera4-only OpenGL ES 2.0 processing component. It:

- Accepts camera frames through an Android `SurfaceTexture` backed by an external OES texture.
- Copies each incoming frame into a bounded ring of RGBA framebuffer textures.
- Targets approximately 48 MiB of intermediate texture memory and uses one to three slots depending on frame dimensions. A single full-resolution slot is the minimum, so very high resolutions can exceed that target.
- Renders the processed texture to the application preview Surface and/or the input Surface supplied by `MediaRecorder`.
- Requests EGL swap interval zero on preview and encoder outputs to avoid unnecessary display-vsync pacing. Devices may reject this; actual output throughput remains measured and device/encoder dependent.
- Applies the camera frame timestamp to encoder output through `eglPresentationTimeANDROID`.
- Reports rendered throughput and a timestamp-derived estimate of skipped camera frames.
- Runs EGL and GLES work on a dedicated `HandlerThread`.

The ring is bounded staging storage, not a way to increase sensor frame rate. It cannot create native frames that the sensor/ISP did not capture; a deeper ring would add latency rather than improve a pipeline that cannot keep up. Requested FPS must be advertised by the camera, and the selected resolution/FPS must be supported by the AVC encoder.

## Active Camera4 capture path

1. Camera4 discovers regular video modes using the camera's `SurfaceTexture` output sizes and minimum frame durations, intersected with AVC encoder size/rate support. High-speed modes use the advertised constrained-session ranges.
2. The GPU pipeline creates its camera input Surface.
3. Camera4 creates an independent camera capture session targeting that input Surface. Regular modes also include the JPEG still-capture target.
4. The pipeline copies and processes each incoming frame, then renders it to the visible preview.
5. During recording, Camera4 prepares a `MediaRecorder` instance and attaches its input Surface as a second EGL output. The recorder encodes/muxes the GPU-rendered frames into MP4 and can include microphone audio.
6. On stop, Camera4 detaches the recorder Surface from EGL before finalizing the MP4.

This stage uses `MediaRecorder` as the hardware encoder/muxer target. A lower-level `MediaCodec`/`MediaMuxer` implementation may replace it later for more explicit control over codec configuration, pacing and track synchronization.

## Native high-speed capture

Camera4 also discovers constrained high-speed modes when the camera advertises the high-speed video capability and the AVC encoder supports the same resolution/FPS. Only fixed FPS ranges of 120 FPS or higher are exposed as discrete choices.

For these modes Camera4 creates a constrained high-speed capture session and uses the platform-generated high-speed repeating request burst. The camera session targets only the GPU input Surface; the JPEG ImageReader is omitted because constrained high-speed sessions allow only preview/encoder-type outputs and support at most two output Surfaces. Still capture and manual sensor/post-processing controls are unavailable while this mode is selected. Camera2's normal mode list is unchanged.

High-speed capture can still exceed the GPU or encoder's processing capacity. Camera4 must measure rendered throughput and timestamp gaps; it must not label a requested or advertised sensor rate as the achieved encoded frame rate without checking the recorded output.

## Current limitations

- The optional gyroscope stabilizer integrates timestamp-aligned rotational motion, smooths a reference orientation, and applies a calibrated projective crop/warp in the GPU output shader. Intrinsics are scaled against the selected center-cropped output aspect ratio, and the homography is converted between camera-image and GL texture coordinate origins. It is off by default and remains experimental pending physical calibration/testing. Gyro EIS is disabled unless Camera2 advertises a real-time sensor timestamp source, since gyro and camera timestamps must share a comparable clock.
- A Camera4 diagnostics panel reports selected/requested FPS, preview EGL-surface FPS, encoder EGL-surface submission FPS, received/output frame counts, timestamp-derived source-frame gaps, texture-ring depth, gyro EIS state and gyro/camera timestamp alignment. Encoder-surface submission FPS is not a substitute for inspecting the encoded MP4.
- The intermediate texture path is RGBA8/SDR. High-bit-depth/HDR output is not implemented.
- Stabilization is rotational only; translation/parallax, rolling-shutter correction, and OIS coordination are not implemented.
- Physical-device tests are still required for camera session combinations, 120/240 FPS availability, rendered/encoded frame rate, audio synchronization, latency, thermals and final recorded-footage crop.

## Next implementation stages

1. Calibrate sensor-to-camera axis mapping and stabilization strength against recorded footage on multiple physical devices.
2. Add translation/parallax and rolling-shutter compensation where sensor metadata makes them feasible.
3. Add encoder-side frame/PTS accounting so diagnostics can distinguish submitted GPU frames from frames actually encoded.
4. Evaluate a dedicated `MediaCodec`/`MediaMuxer` implementation for explicit timestamp, bitrate, profile/level and track control.
5. Validate actual encoded files on supported devices, including thermal soak and long-recording behavior.

Each stage remains independently reviewable. Camera4 stays experimental until physical-device tests confirm stable preview, recording and output consistency.
