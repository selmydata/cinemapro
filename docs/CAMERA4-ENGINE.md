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

## Important current limitation

This is the engine-separation foundation, not the completed Camera4 processing pipeline. In this phase, both engines use separate instances of the existing Camera2-backed `CameraController`. Camera4 therefore does not yet provide gyroscope stabilization, custom frame warping, additional frame-rate modes, or a distinct encoder path.

Future Camera4 capture and processing code must be implemented behind `CameraBackend` and owned by `Camera4Engine`. Do not add experimental processing to `CameraController` or change Camera2's behavior to make Camera4 work.

## Planned implementation sequence

1. Add a Camera4-specific backend and capability snapshot without changing Camera2 behavior.
2. Build timestamp-aligned sensor ingestion for gyroscope and device-orientation data.
3. Develop the motion-compensation model and validate it against actual camera metadata and sensor characteristics.
4. Add a dedicated preview/recording processing path, with explicit lifecycle and back-pressure handling.
5. Validate stabilization, latency, thermals, and encoded-frame crop from recorded footage on supported devices.

Each stage must remain independently reviewable. Camera4 stays experimental until device testing confirms the preview and encoded output agree.
