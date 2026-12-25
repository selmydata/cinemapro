# Camera4 engine architecture

## Objective

Camera4 is a parallel, experimental capture engine. It must not replace or silently mutate the stable Camera2 engine. Users can choose the engine explicitly, and each engine owns an independent backend and camera-session lifecycle.

## Current foundation

- `CameraBackend` defines the low-level camera operations consumed by the app.
- `CameraEngine` owns one backend and presents the app-facing capture API.
- `Camera2Engine` is the stable/default engine.
- `Camera4Engine` is an isolated experimental engine with its own backend instance.
- `CameraEngineFactory` creates the selected engine.
- The engine choice is persisted in app preferences and may be changed only when recording is stopped.
- Switching closes the active engine before opening the next one.
- An explicitly selected engine that fails to open reports an error; the app does not silently fall back.

## GPU frame-pipeline groundwork

`Camera4GpuFramePipeline` is the first Camera4-only GPU processing component. It:

- Consumes camera frames through an Android `SurfaceTexture` backed by an external OES texture.
- Copies each incoming frame into a bounded ring of RGBA framebuffer textures.
- Targets approximately 48 MiB of intermediate texture memory and uses one to three slots depending on frame dimensions. A single full-resolution slot is the minimum, so very high resolutions can exceed that target.
- Renders the processed texture to a preview output Surface and/or a `MediaCodec` input Surface.
- Applies the camera frame timestamp to encoder output through `eglPresentationTimeANDROID`.
- Reports rendered throughput and an estimated skipped-frame count derived from camera timestamps.
- Runs EGL and GLES work on a dedicated `HandlerThread`.

The ring is bounded staging storage, not a way to increase sensor frame rate. It cannot create native frames that the sensor/ISP did not capture, and a deeper ring would add latency rather than improve a pipeline that cannot keep up. Requested FPS still has to be advertised by the camera capture capabilities, and the encoder must support the selected size/rate.

**Integration status:** this component is not yet attached to Camera4's active camera session. The current selectable Camera4 backend still uses its own Camera2-backed `CameraController` instance. A dedicated Camera4 backend must attach the pipeline's returned input Surface to its camera repeating request, own the MediaCodec/MediaMuxer lifecycle, and close the camera session before shutting down the GPU pipeline. Until that integration lands, normal Camera4 preview and recording do not pass through this GPU component.

The current intermediate path is RGBA8/SDR. High-bit-depth/HDR output, motion warping, stabilization, and sensor-fusion processing remain separate follow-up work.

## Important current limitation

This remains staged infrastructure, not a completed Camera4 capture pipeline. Camera4 does not yet provide GPU-processed recording, gyroscope stabilization, custom frame warping, or additional native sensor frame-rate modes. Do not add experimental processing to `CameraController` or change Camera2's behavior to make Camera4 work.

## Planned implementation sequence

1. Implement a Camera4-specific backend that attaches the GPU pipeline's input Surface to an independent camera capture session and discovers the camera's high-speed capabilities.
2. Add a dedicated `MediaCodec`/ `MediaMuxer` recording path that feeds the GPU encoder output Surface.
3. Add timestamp-aligned gyroscope and device-orientation ingestion.
4. Develop motion compensation and GPU frame warping, validating against actual camera metadata and sensor characteristics.
5. Add explicit frame pacing/back-pressure policy and expose effective capture, rendered, and encoded FPS separately.
6. Validate output latency, frame drops, thermals, stabilization, and encoded-frame crop from recorded footage on supported physical devices.

Each stage must remain independently reviewable. Camera4 stays experimental until device testing confirms the preview and encoded output agree.
