package com.cinemapro.camera;

import android.app.Activity;
import android.graphics.Color;
import android.view.Gravity;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

/** Renders the Sony-style in-workspace menu and its experimental-feature list. */
final class WorkspaceMenuController {
    interface Host {
        int dp(float value);
        String projectName();
        String frameLineValue();
        boolean isAudioRecordingEnabled();
        boolean isToggleEnabled(String key);
        void setToggleEnabled(String key, boolean enabled);
        void onMenuAction(String action);
        void dismissMenu();
        void returnToMenu();
    }

    private final Activity activity;
    private final Host host;

    WorkspaceMenuController(Activity activity, Host host) {
        this.activity = activity;
        this.host = host;
    }

    LinearLayout createMenu() {
        LinearLayout panel = createPanel("Menu", false);
        LinearLayout rows = contentRows(panel);
        addAction(rows, "Open project", host.projectName(), "open_project");
        addAction(rows, "Cinema Library", "", "cinema_library");
        addToggle(rows, "Stabilizer", "stabilizer");
        addToggle(rows, "Metered manual", "metered_manual");
        addAction(rows, "Frame lines", host.frameLineValue(), "frame_lines");
        addToggle(rows, "Grid lines", "grid_lines");
        addToggle(rows, "Level", "level");
        addAction(rows, "Level calibration", "", "level_calibration");
        addToggle(rows, "Intelligent wind filter", "wind_filter");
        addToggle(rows, "Audio recording", "audio_recording");
        addAction(rows, "Tutorial", "", "tutorial");
        addAction(rows, "Experimental", "", "experimental");
        return panel;
    }

    LinearLayout createExperimental() {
        LinearLayout panel = createPanel("Experimental", true);
        LinearLayout rows = contentRows(panel);
        addToggle(rows, "Full sensor framing", "full_sensor_framing");
        return panel;
    }

    LinearLayout createTutorial() {
        LinearLayout panel = createPanel("Tutorial", true);
        LinearLayout rows = contentRows(panel);
        addInformation(rows, "Camera controls",
                "Select a control tile on the right to change resolution, frame rate, look, lens, exposure, white balance, shutter, or focus.");
        addInformation(rows, "Project menu",
                "Use this menu for project actions, viewfinder guides, camera options, and experimental features.");
        addInformation(rows, "Recording",
                "Press REC to start a clip. The viewfinder expands while recording. Press STOP to finish and return to the controls.");
        addInformation(rows, "Frame grab",
                "Use GRAB to capture a still frame from the live preview when recording is stopped.");
        return panel;
    }

    private LinearLayout createPanel(String title, boolean back) {
        LinearLayout panel = new SwipeDismissLayout(activity, host::dismissMenu);
        panel.setOrientation(LinearLayout.VERTICAL);
        panel.setBackgroundColor(Color.rgb(16, 17, 20));
        panel.setPadding(host.dp(6), host.dp(3), host.dp(6), host.dp(4));

        LinearLayout header = new LinearLayout(activity);
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.setOrientation(LinearLayout.HORIZONTAL);
        if (back) {
            TextView backButton = text("‹", 26, "#E8B64C");
            backButton.setGravity(Gravity.CENTER);
            backButton.setOnClickListener(v -> host.returnToMenu());
            header.addView(backButton, new LinearLayout.LayoutParams(host.dp(34), host.dp(38)));
        }
        TextView heading = text(title, 13, "#E8E8E8");
        heading.setLetterSpacing(0.02f);
        header.addView(heading, new LinearLayout.LayoutParams(0, host.dp(38), 1));
        panel.addView(header);
        return panel;
    }

    private LinearLayout contentRows(LinearLayout panel) {
        ScrollView scroll = new ScrollView(activity);
        scroll.setFillViewport(false);
        scroll.setOverScrollMode(View.OVER_SCROLL_NEVER);
        scroll.setVerticalScrollBarEnabled(false);
        LinearLayout rows = new LinearLayout(activity);
        rows.setOrientation(LinearLayout.VERTICAL);
        scroll.addView(rows);
        panel.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1));
        return rows;
    }

    private void addAction(LinearLayout rows, String label, String value, String action) {
        LinearLayout row = createRow(label, value.isEmpty() ? "›" : value);
        row.setOnClickListener(v -> host.onMenuAction(action));
        addDivider(rows, row);
    }

    private void addToggle(LinearLayout rows, String label, String key) {
        boolean enabled = isEnabled(key);
        LinearLayout row = createRow(label, enabled ? "On" : "Off");
        TextView value = (TextView) row.getChildAt(1);
        row.setOnClickListener(v -> {
            boolean next = !isEnabled(key);
            setEnabled(key, next);
            value.setText(next ? "On" : "Off");
        });
        addDivider(rows, row);
    }

    private boolean isEnabled(String key) {
        return "audio_recording".equals(key)
                ? host.isAudioRecordingEnabled() : host.isToggleEnabled(key);
    }

    private void setEnabled(String key, boolean enabled) {
        host.setToggleEnabled(key, enabled);
    }

    private LinearLayout createRow(String label, String value) {
        LinearLayout row = new LinearLayout(activity);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(host.dp(6), 0, host.dp(6), 0);
        TextView name = text(label, 11, "#D5D6D8");
        name.setSingleLine(true);
        name.setEllipsize(android.text.TextUtils.TruncateAt.END);
        row.addView(name, new LinearLayout.LayoutParams(0, host.dp(40), 1));
        TextView selected = text(value, 11, "#E8B64C");
        selected.setSingleLine(true);
        selected.setEllipsize(android.text.TextUtils.TruncateAt.END);
        selected.setMaxWidth(host.dp(72));
        selected.setGravity(Gravity.CENTER_VERTICAL | Gravity.RIGHT);
        row.addView(selected, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, host.dp(40)));
        row.setBackgroundColor(Color.TRANSPARENT);
        return row;
    }

    private void addInformation(LinearLayout rows, String title, String detail) {
        LinearLayout block = new LinearLayout(activity);
        block.setOrientation(LinearLayout.VERTICAL);
        block.setPadding(host.dp(7), host.dp(8), host.dp(7), host.dp(8));
        TextView heading = text(title, 11, "#E8B64C");
        TextView description = text(detail, 10, "#BFC1C4");
        description.setPadding(0, host.dp(4), 0, 0);
        description.setLineSpacing(host.dp(1), 1f);
        block.addView(heading);
        block.addView(description);
        addDivider(rows, block);
    }

    private void addDivider(LinearLayout rows, View row) {
        rows.addView(row, new LinearLayout.LayoutParams(-1, -2));
        View divider = new View(activity);
        divider.setBackgroundColor(Color.rgb(42, 44, 47));
        rows.addView(divider, new LinearLayout.LayoutParams(-1, host.dp(1)));
    }

    private TextView text(String value, int size, String color) {
        TextView view = new TextView(activity);
        view.setText(value);
        view.setTextSize(size);
        view.setTextColor(Color.parseColor(color));
        return view;
    }
}
