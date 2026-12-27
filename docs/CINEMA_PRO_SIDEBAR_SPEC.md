# Cinema Pro sidebar settings specification

## Decisions
- Camera-setting choices open in a modal overlay above the live camera interface; the viewfinder remains visible behind the dimmed backdrop.
- Discrete choices are vertically scrollable, show the active value, and apply immediately when tapped.
- Selecting a value closes the overlay. Tapping outside it, using its close control, or pressing system Back dismisses it without changing the setting.
- Project navigation and project-name editing remain in the right-hand sidebar; capture actions remain available outside that sidebar.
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
- LENS: discovered camera choices with focal lengths, aperture, active-array dimensions, and camera ID details where advertised. Selecting a lens starts the camera switch and closes the overlay; the active camera remains authoritative if the switch fails.
- ISO: AUTO and supported manual sensor sensitivity values. When manual sensor control is unavailable, show AUTO with the capability limitation rather than opening a legacy dialog.
- WHITE BALANCE: AUTO and supported AWB presets with descriptions. Kelvin/tint controls remain future work until supported by the camera pipeline.
- SHUTTER: AUTO and supported manual exposure times, bounded by sensor exposure range and the selected frame period. When manual sensor control is unavailable, show AUTO with the limitation.
- FOCUS: AF and supported manual focus distances. When manual focus is unavailable, show AF and the limitation.
- ASPECT: 16:9, 21:9, 1.59:1, 65:24, 4:3, and 4:3 Full Sensor. Display the sensor-array ratio when Camera2 reports it. These are preview framing guides, not a claim that every output stream is physically read out at that aspect ratio.

## Project action panel
The + menu also uses the sidebar. It provides Project Settings, Cinema Library, Frame Lines, and Audio Recording. Audio on/off uses the same discrete selection overlay. Project naming uses an inline text editor in the sidebar with CANCEL and SET. The media library remains a content browser rather than a camera-setting selector.

## Transaction semantics
Capture the displayed active value when the overlay opens. A tap applies the chosen value and closes the overlay. Outside tap, the close control, and system Back dismiss without applying a value. Lens selection starts the camera switch only after a row is chosen; the overlay closes while the camera reopens, and the active camera remains authoritative if the switch fails. Camera session limitations and recording-time restrictions remain authoritative.

## Architecture
The existing Java/XML screen remains the foundation. A reusable, UI-only DiscreteSelectionOverlay renders camera-setting choices and returns the selected string to the caller; it has no Camera2 or Camera4 dependencies. The settings sidebar retains project navigation and project-name editing, while capture actions stay outside the selector. Camera4 Engine is explicitly out of scope. Advanced Kelvin/tint, shutter angle, focus peaking, and custom LUT support are not claimed by this implementation.
