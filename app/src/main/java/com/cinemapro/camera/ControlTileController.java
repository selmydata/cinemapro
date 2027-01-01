package com.cinemapro.camera;

import android.app.Activity;
import android.widget.LinearLayout;
import android.widget.TextView;

/**
 * Binds the XML control tiles to their labels, values, and click actions.
 *
 * This class deliberately owns no camera or preference state. MainActivity
 * remains responsible for deciding what a selected tile should do.
 */
final class ControlTileController {
    private final Activity activity;

    ControlTileController(Activity activity) {
        this.activity = activity;
    }

    void bind(int id, String title, String value, Runnable action) {
        LinearLayout item = activity.findViewById(id);
        ((TextView) item.findViewById(R.id.control_label)).setText(title);
        ((TextView) item.findViewById(R.id.control_value)).setText(value);
        item.setOnClickListener(view -> action.run());
    }

    void setValue(int id, String value) {
        LinearLayout item = activity.findViewById(id);
        ((TextView) item.findViewById(R.id.control_value)).setText(value);
    }
}
