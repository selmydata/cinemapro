# Cinema Pro sidebar settings specification

## Decisions
- Camera settings and the project action menu open in the existing right-hand sidebar; the viewfinder and capture actions remain visible.
- Changes to camera settings apply live to the camera preview while a panel is open.
- Every selector has persistent CANCEL and SET actions.
- SET keeps the current pending selection. CANCEL restores the value captured when the panel opened.
- Navigation supports a back arrow, a rightward swipe gesture, and the system Back action.
- Camera changes that require a session restart remain subject to Camera2 session readiness and recording restrictions.

## Visual language
Use a near-black panel surface (#101114), near-black selected rows (#050607), primary text (#E8E8E8), secondary text (#BFC1C4), muted metadata (#858A90), and warm amber selection accents (#E8B64C). Keep rows compact and dividers subtle. Avoid gradients, rounded cards, and oversized controls.

## Tile hierarchy
Every camera tile uses the same two-level information hierarchy:
1. Control name, with a compact right-facing chevron.
2. Current value, highlighted in amber.

All nine tiles use this treatment: Resolution, FPS, LOOK, Aspect, Lens, ISO, WB, Shutter, and Focus.

## Panel inventory
- LOOK: vertical selector containing only Camera2 effects advertised by the active camera. Include a short effect description. These are camera effects, not Sony VENICE CS LUTs.
- RESOLUTION: supported MediaRecorder output sizes, with dimensions and compatible frame rates.
- FPS: only frame rates supported by the selected camera, output size, and recording configuration. Show the active output size as supporting detail.
- LENS: discovered camera choices with focal lengths, aperture, active-array dimensions, and camera ID details where advertised. Selecting a lens previews the camera switch; cancellation restores the previous camera, including a deferred restore if the device is still reopening.
- ISO: AUTO and supported manual sensor sensitivity values. When manual sensor control is unavailable, show AUTO with the capability limitation rather than opening a legacy dialog.
- WHITE BALANCE: AUTO and supported AWB presets with descriptions. Kelvin/tint controls remain future work until supported by the camera pipeline.
- SHUTTER: AUTO and supported manual exposure times, bounded by sensor exposure range and the selected frame period. When manual sensor control is unavailable, show AUTO with the limitation.
- FOCUS: AF and supported manual focus distances. When manual focus is unavailable, show AF and the limitation.
- ASPECT: 16:9, 21:9, 1.59:1, 65:24, 4:3, and 4:3 Full Sensor. Display the sensor-array ratio when Camera2 reports it. These are preview framing guides, not a claim that every output stream is physically read out at that aspect ratio.

## Project action menu
The menu is a scrollable panel inside the existing right workspace. It must not cover the camera preview or capture actions with a full-screen dialog. The menu follows the supplied original-app screenshots and keeps the row label on the left and the current value or navigation marker on the right.

Menu order:
1. Open project
2. Cinema Library
3. Stabilizer
4. Metered manual
5. Frame lines
6. Grid lines
7. Level
8. Level calibration
9. Intelligent wind filter
10. Audio recording
11. Tutorial
12. Experimental

Experimental is always the final entry. It opens a nested toggle list, also inside the right workspace. The initial experimental entry is Full sensor framing. This toggle is intentionally isolated from normal camera settings so that experimental preview behavior can be enabled or disabled without changing recording defaults.

The current app has one named recording project, so Open project currently routes to its inline project-name editor; a multi-project browser requires separate project-management storage. Cinema Library remains a media browser rather than a camera-setting selector. Frame lines opens the aspect-ratio framing selector. Grid lines controls the existing 3x3 overlay. Audio recording remains connected to the existing audio preference. Stabilizer, Metered manual, Level, Intelligent wind filter, and Full sensor framing currently persist their menu toggle state only; their corresponding camera-pipeline behavior is not implied by the menu switch. Level calibration remains a separate action and is not yet implemented.

## Transaction semantics
Capture the displayed active value when the panel opens. A changed choice is applied immediately. SET closes the panel and keeps the new value. CANCEL, the back arrow, a rightward swipe, or system Back reapplies the captured value and closes the panel. For lens switches that are still in progress, restore the original camera after the current reopen completes. Camera session limitations and recording-time restrictions remain authoritative.

## Architecture
The existing Java/XML screen remains the foundation. The right workspace hosts the camera-setting tiles, project action menu, menu subpages, and option selectors. Menu and selector transitions remain confined to that column; capture actions are outside the panel state switch and the live viewfinder remains visible. Camera4 Engine is explicitly out of scope. Advanced Kelvin/tint, shutter angle, focus peaking, and custom LUT support are not claimed by this implementation.
