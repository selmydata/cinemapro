# Cinema Pro UI fidelity pass

## Reference target
This pass uses Sony's official Xperia 1 V Cinema Pro home-screen diagram as the primary layout reference:
https://helpguide.sony.net/mobile/xperia-1m5/v1/en/contents/launch_cinema_pro.html

The screen is organized around:
- A large viewfinder on the left.
- A compact project header and project-level settings at the top of the right column.
- A dense two-column clip-parameter matrix beneath the clip number.
- A lower instrument strip for timecode and status, a thumbnail reel, and DISP / Grab / REC actions.

## Implementation decisions
- Preserve the existing Camera2 session, preview surface, capture actions, option-panel container, and all current control IDs.
- Reduce parameter-cell height and remove generic chevrons, oversized spacing, and card-like styling.
- Move frame-line selection to the lower metadata strip and add a DISP shortcut to toggle the existing guide overlay.
- Mirror the selected FPS in the project-settings header while retaining the existing single Camera2 FPS control. Project FPS and clip FPS are not independent yet.
- Reduce clip thumbnails to fit the compact reel and remove the artificial VIDEO/FRAME overlay.
- Display available external storage in the memory indicator instead of process heap usage.
- Keep unsupported audio meters, histogram, focus peaking, and Metered Manual out of the UI until their data sources and controls exist; do not draw fake live meters.

## Out of scope
- Camera2 capture semantics and camera selection.
- Camera4 Engine and GPU processing.
- Adding new recording or image-processing capabilities.
