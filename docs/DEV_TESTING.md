# Development Branch — dev-testing

[![Branch](https://img.shields.io/badge/Branch-dev--testing-orange?style=flat-square&logo=git)](https://github.com/selmydata/cinemapro/tree/dev-testing)
[![Experimental](https://img.shields.io/badge/Status-Experimental-red?style=flat-square)](https://github.com/selmydata/cinemapro/tree/dev-testing)

## Purpose

This branch is a controlled workspace for camera-discovery research and diagnostic tooling for Cinema Pro for Android. The main application continues to use Android's standard Camera2 and media APIs. Experimental discovery work must not silently change the stable Camera2 path or the release pipeline.

The immediate task is to establish what camera devices and physical-camera routes an ordinary third-party Android application can actually use. HAL dumps are useful evidence, but app-visible Camera2 results are the operational source of truth.

## Separation rules

- Keep the existing Cinema Pro application module and its default Camera2 behavior intact while discovery is being validated.
- Keep the diagnostic utility under `tools/camera2-diagnostics/` as an independent Gradle project with a distinct application ID.
- Use the dedicated `camera2-diagnostics.yml` workflow. It builds only the diagnostic project and uploads a debug APK artifact.
- Do not publish the diagnostic APK as a Cinema Pro release.
- Do not add the diagnostic project as a module in the main `settings.gradle`.
- Do not wire diagnostic build outputs into the existing Android CI or alpha-release workflow.
- Camera4 remains a separate engine initiative. Discovery results may inform its shared camera registry, but this branch does not replace or merge camera pipelines.

## Current diagnostic scope

1. Enumerate IDs returned by `CameraManager.getCameraIdList()`.
2. Inspect each visible ID's facing, focal lengths, apertures, sensor geometry, hardware level, capabilities, output sizes, and advertised AE target FPS ranges.
3. List physical IDs reported by logical cameras without assuming those IDs can be independently opened.
4. Attempt to open each app-visible camera ID and record the result.
5. For each logical camera's physical IDs, attempt a physical output configuration through the logical parent and wait for an image frame.
6. Export the report through Android's share sheet for collection with bug reports.

## Build locally

The diagnostic project is self-contained and uses the same Android Gradle Plugin and SDK conventions as the parent repository.

```sh
gradle --no-daemon -p tools/camera2-diagnostics :app:assembleDebug
```

Expected APK:

`tools/camera2-diagnostics/app/build/outputs/apk/debug/app-debug.apk`

## Workflow

The dedicated workflow runs for pushes and pull requests targeting `dev-testing` when the diagnostic project or its workflow changes, and can also be started manually. It does not build or package the Cinema Pro application.

## Acceptance criteria

- The report distinguishes app-visible camera IDs from physical IDs reported by a logical camera.
- An independent-open test is recorded for every ID returned by `getCameraIdList()`.
- A physical route is counted as successful only after the parent logical camera configures the physical output and an image is received.
- Unsupported API levels, permission failures, camera contention, timeouts, and configuration failures are recorded as limitations or failures rather than silently treated as success.
- No changes are made to Cinema Pro's runtime camera pipeline as part of the diagnostic app work.
