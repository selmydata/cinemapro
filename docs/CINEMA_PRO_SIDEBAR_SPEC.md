# Cinema Pro sidebar settings specification

## Decisions
- Settings open in the existing right-hand sidebar; the viewfinder and capture actions remain visible.
- Changes apply live to the camera preview while a panel is open.
- Every option panel has persistent CANCEL and SET actions.
- SET accepts the pending selection. CANCEL restores the value captured when the panel opened.
- Navigation supports a back arrow and a rightward swipe gesture.

## Visual language
Use a near-black panel surface (#101114), near-black selected rows (#050607), primary text (#E8E8E8), secondary text (#BFC1C4), and warm amber selection accents (#E8B64C). Keep rows compact and dividers subtle. Avoid gradients, rounded cards, and oversized controls.

## Panel inventory
- LOOK: vertical selector containing only Camera2 effects advertised by the active camera. These are camera effects, not Sony VENICE CS LUTs.
- FPS: only frame rates supported by the selected camera, output size, and recording configuration.
- LENS: discovered camera choices with focal length, aperture, and camera ID details where available.
- ISO: AUTO and supported manual sensor sensitivity values.
- WHITE BALANCE: AUTO and supported AWB presets; Kelvin/tint controls are future work until the camera pipeline supports them.
- SHUTTER: AUTO and supported manual exposure times, bounded by sensor exposure range and selected frame period.
- FOCUS: AF and supported manual focus distances.
- ASPECT: 16:9, 21:9, 1.59:1, 65:24, 4:3, and 4:3 Full Sensor. Unsupported crop/stream combinations must not be represented as working sensor modes.
- RESOLUTION: supported MediaRecorder output sizes; changing resolution may require a compatible frame-rate change and capture-session reconfiguration.

## Transaction semantics
Capture the displayed active value when the panel opens. A changed choice is applied immediately. SET closes the panel and keeps the new value. CANCEL, the back arrow, or swipe-back reapplies the captured value and closes the panel. Camera session limitations and recording-time restrictions remain authoritative.

## Architecture
The existing Java/XML screen remains the foundation. The settings sidebar hosts a grid state and dedicated option-panel state; capture actions are outside that state switch. Camera4 Engine is explicitly out of scope. Advanced Kelvin/tint, shutter angle, focus peaking, and custom LUT support are not claimed by this first implementation.
