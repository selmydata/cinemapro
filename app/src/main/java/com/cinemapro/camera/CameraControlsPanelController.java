package com.cinemapro.camera;

import android.app.Activity;
import android.widget.LinearLayout;
import android.widget.TextView;

/** Binds and refreshes the camera setting tiles from the video and exposure controllers. */
final class CameraControlsPanelController {
    private final Activity activity;
    private final ControlTileController tiles;
    private final VideoModeController videoModes;
    private final ExposureControlController exposure;

    CameraControlsPanelController(Activity activity, VideoModeController videoModes,
            ExposureControlController exposure) {
        this.activity = activity;
        this.videoModes = videoModes;
        this.exposure = exposure;
        tiles = new ControlTileController(activity);
    }

    void bind() {
        tiles.bind(R.id.resolution_control, "RESOLUTION", videoModes.getResolution(), videoModes::chooseResolution);
        tiles.bind(R.id.fps_control, "FPS", videoModes.getFrameRateLabel(), videoModes::chooseFrameRate);
        tiles.bind(R.id.look_control, "LOOK", videoModes.getLook(), videoModes::chooseLook);
        tiles.bind(R.id.aspect_control, "ASPECT", videoModes.getAspectRatio(), videoModes::chooseAspectRatio);
        tiles.bind(R.id.lens_control, "LENS", videoModes.getLens(), videoModes::chooseLens);
        tiles.bind(R.id.iso_control, "ISO", exposure.iso(), exposure::chooseIso);
        tiles.bind(R.id.wb_control, "WB", exposure.whiteBalance(), exposure::chooseWhiteBalance);
        tiles.bind(R.id.shutter_control, "SHUTTER", exposure.shutter(), exposure::chooseShutter);
        tiles.bind(R.id.focus_control, "FOCUS", exposure.focus(), exposure::chooseFocus);
        tiles.bind(R.id.ev_control, "EV", exposure.exposureCompensationLabel(), exposure::chooseExposureCompensation);
        tiles.bind(R.id.ae_lock_control, "AE LOCK", exposure.aeLockLabel(), exposure::chooseAeLock);
    }

    void refresh() {
        tiles.setValue(R.id.resolution_control, videoModes.getResolution());
        tiles.setValue(R.id.fps_control, videoModes.getFrameRateLabel());
        tiles.setValue(R.id.look_control, videoModes.getLook());
        tiles.setValue(R.id.aspect_control, videoModes.getAspectRatio());
        tiles.setValue(R.id.lens_control, videoModes.getLens());
        tiles.setValue(R.id.iso_control, exposure.iso());
        tiles.setValue(R.id.wb_control, exposure.whiteBalance());
        tiles.setValue(R.id.shutter_control, exposure.shutter());
        tiles.setValue(R.id.focus_control, exposure.focus());
        tiles.setValue(R.id.ev_control, exposure.exposureCompensationLabel());
        tiles.setValue(R.id.ae_lock_control, exposure.aeLockLabel());
    }

    String valueForTitle(String title) {
        int id;
        switch (title.toUpperCase(java.util.Locale.US)) {
            case "ASPECT RATIO": id = R.id.aspect_control; break;
            case "ISO": id = R.id.iso_control; break;
            case "RESOLUTION": id = R.id.resolution_control; break;
            case "FRAME RATE": id = R.id.fps_control; break;
            case "LENS DISCOVERY": id = R.id.lens_control; break;
            case "SHUTTER SPEED": id = R.id.shutter_control; break;
            case "LOOK": id = R.id.look_control; break;
            case "FOCUS": id = R.id.focus_control; break;
            case "WHITE BALANCE": id = R.id.wb_control; break;
            case "EXPOSURE": id = R.id.ev_control; break;
            case "AE LOCK": id = R.id.ae_lock_control; break;
            default: return "";
        }
        LinearLayout item = activity.findViewById(id);
        TextView value = item == null ? null : item.findViewById(R.id.control_value);
        return value == null ? "" : value.getText().toString();
    }
}
