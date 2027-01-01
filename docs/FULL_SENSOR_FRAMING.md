# Experimental full-sensor framing

Full-sensor framing is an optional preview mode exposed from the Experimental menu. It attempts to display a wider sensor-area preview while preserving the selected video recording format.

## Behavior

- The preview controller compares Camera2 `SurfaceHolder` output sizes with the current lens's active-array aspect ratio.
- It selects the largest supported preview size within the existing 1920×1080 preview cap when its aspect ratio is within 1.5% of the active-array ratio.
- The MediaRecorder output resolution, frame rate, and recording aspect ratio remain unchanged.
- The overlay darkens the part of the preview outside the recording output rectangle, draws diagonal hatching in the part of the recording output outside the chosen aspect-ratio guide, and outlines both rectangles.
- Disabling the toggle restores the normal preview buffer selection.
- If no sufficiently close preview size exists, or if Camera2 rejects the wider preview session, the controller falls back to the normal recording-aspect preview.

## Limitations

This is not a RAW sensor readout mode. The active-array rectangle is used as an aspect-ratio reference; Camera2 stream outputs may still be cropped, scaled, or otherwise processed by the device's camera HAL. A preview stream size being listed by Camera2 does not guarantee that it can be combined with every recorder and still-capture output in one capture session.

The feature therefore remains experimental and must be validated on physical devices. A fallback to standard preview is expected on devices that do not support the wider stream combination. If the recorder and wider preview cannot be configured together, that recording attempt fails and the camera returns to standard preview so the user can retry.

## Device validation

1. Enable Experimental → Full sensor framing while the camera is idle.
2. Confirm that the preview uses a wider aspect ratio where the device advertises a suitable stream.
3. Confirm that the dimmed region is outside the selected recording output boundary and the hatched region is between the recording boundary and framing guide.
4. Change the selected recording resolution and aspect ratio; verify that both boundaries update.
5. Start and stop recording; confirm that the recording retains its selected resolution and frame rate.
6. Confirm that devices rejecting the wider preview stream recover to the standard preview instead of remaining without a camera image.
7. Disable the experimental option and verify that the standard preview layout returns.
