package com.cinemapro.camera;

import android.app.Activity;
import android.graphics.Color;
import android.os.Build;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

/** Sony-style global menu, presented over a dimmed camera workspace. */
final class WorkspaceMenuController {
    interface Host {
        int dp(float value);
        String frameLineValue();
        boolean isAudioRecordingEnabled();
        boolean isToggleEnabled(String key);
        void setToggleEnabled(String key, boolean enabled);
        void onMenuAction(String action);
        void dismissMenu();
        void returnToMenu();
    }

    private static final int PANEL_BACKGROUND = Color.rgb(34, 34, 34);
    private static final int PRIMARY_TEXT = Color.rgb(224, 224, 224);
    private static final int SECONDARY_TEXT = Color.rgb(158, 158, 158);
    private static final int ACCENT = Color.rgb(255, 170, 0);

    private final Activity activity;
    private final Host host;

    WorkspaceMenuController(Activity activity, Host host) {
        this.activity = activity;
        this.host = host;
    }

    FrameLayout createMenu() {
        return createOverlay("Menu", false, 0);
    }

    FrameLayout createExperimental() {
        return createOverlay("Experimental", true, 1);
    }

    FrameLayout createTutorial() {
        return createOverlay("Tutorial", true, 2);
    }

    private FrameLayout createOverlay(String title, boolean showBack, int page) {
        FrameLayout overlay = new FrameLayout(activity);
        overlay.setTag("workspace-menu-overlay");
        overlay.setClickable(true);
        overlay.setFocusableInTouchMode(true);

        View dimLayer = new View(activity);
        dimLayer.setTag("workspace-menu-dismiss-surface");
        dimLayer.setBackgroundColor(Color.argb(128, 0, 0, 0));
        dimLayer.setContentDescription("Dismiss menu");
        dimLayer.setOnClickListener(view -> host.dismissMenu());
        overlay.addView(dimLayer, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT));

        SwipeDismissLayout panel = new SwipeDismissLayout(activity, host::dismissMenu);
        panel.setTag("workspace-menu-panel");
        panel.setOrientation(LinearLayout.VERTICAL);
        panel.setBackgroundColor(PANEL_BACKGROUND);
        panel.setPadding(host.dp(4), host.dp(2), host.dp(4), host.dp(4));

        LinearLayout header = new LinearLayout(activity);
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setPadding(host.dp(4), 0, host.dp(4), 0);

        if (showBack) {
            TextView backButton = text("‹", 25f, ACCENT);
            backButton.setGravity(Gravity.CENTER);
            backButton.setContentDescription("Back to menu");
            backButton.setOnClickListener(view -> host.returnToMenu());
            header.addView(backButton, new LinearLayout.LayoutParams(
                    host.dp(32), host.dp(40)));
        }

        TextView heading = text(title, 14f, PRIMARY_TEXT);
        heading.setTag("workspace-menu-title");
        heading.setSingleLine(true);
        heading.setLetterSpacing(0.025f);
        header.addView(heading, new LinearLayout.LayoutParams(
                0, host.dp(40), 1f));
        panel.addView(header, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, host.dp(40)));

        View headerDivider = new View(activity);
        headerDivider.setBackgroundColor(Color.rgb(58, 58, 58));
        panel.addView(headerDivider, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, host.dp(1)));

        ScrollView scroll = new ScrollView(activity);
        scroll.setFillViewport(true);
        scroll.setOverScrollMode(View.OVER_SCROLL_NEVER);
        scroll.setVerticalScrollBarEnabled(false);

        LinearLayout rows = new LinearLayout(activity);
        rows.setOrientation(LinearLayout.VERTICAL);
        rows.setPadding(0, host.dp(4), 0, host.dp(4));
        scroll.addView(rows, new ScrollView.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));

        if (page == 0) {
            populateMenu(rows);
        } else if (page == 1) {
            populateExperimental(rows);
        } else {
            populateTutorial(rows);
        }

        panel.addView(scroll, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        overlay.addView(panel, new FrameLayout.LayoutParams(
                menuPanelWidth(), menuPanelHeight(), Gravity.RIGHT | Gravity.TOP));
        overlay.requestFocus();
        return overlay;
    }

    private void populateMenu(LinearLayout rows) {
        addSection(rows, section -> {
            addAction(section, "Open project", "›", "open_project");
            addAction(section, "Cinema Library", "", "cinema_library");
        });

        addSection(rows, section -> {
            addToggle(section, "Stabilizer", "stabilizer");
            addToggle(section, "Metered manual", "metered_manual");
        });

        addSection(rows, section -> {
            addAction(section, "Frame lines", host.frameLineValue(), "frame_lines");
            addToggle(section, "Grid lines", "grid_lines");
            addToggle(section, "Level", "level");
            addAction(section, "Level calibration", "", "level_calibration");
            addToggle(section, "Intelligent wind filter", "wind_filter");
        });

        addSection(rows, section -> {
            addToggle(section, "Audio recording", "audio_recording");
            addAction(section, "Tutorial", "›", "tutorial");
            addAction(section, "Experimental", "›", "experimental");
        });
    }

    private void populateExperimental(LinearLayout rows) {
        addSection(rows, section ->
                addToggle(section, "Full sensor framing", "full_sensor_framing"));
    }

    private void populateTutorial(LinearLayout rows) {
        addInformation(rows, "Camera controls",
                "Select a control tile to change resolution, frame rate, look, lens, exposure, white balance, shutter, or focus.");
        addInformation(rows, "Project menu",
                "Use this menu for project actions, viewfinder guides, audio settings, and experimental features.");
        addInformation(rows, "Recording",
                "Press REC to start a clip. Press STOP to finish and return to the controls.");
        addInformation(rows, "Frame grab",
                "Use GRAB to capture a still frame from the live preview while recording is stopped.");
    }

    private void addSection(LinearLayout rows, SectionBuilder builder) {
        LinearLayout section = new LinearLayout(activity);
        section.setOrientation(LinearLayout.VERTICAL);
        builder.build(section);

        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        params.bottomMargin = host.dp(8);
        rows.addView(section, params);
    }

    private void addAction(LinearLayout rows, String label, String value, String action) {
        LinearLayout row = createRow(label, value, 40, "›".equals(value));
        row.setTag("menu_action_" + action);
        row.setOnClickListener(view -> host.onMenuAction(action));
        rows.addView(row, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, host.dp(40)));
    }

    private void addToggle(LinearLayout rows, String label, String key) {
        boolean enabled = isEnabled(key);
        LinearLayout row = createRow(label, enabled ? "On" : "Off", 48, false);
        row.setTag("menu_toggle_" + key);
        TextView value = (TextView) row.getChildAt(1);
        value.setTextColor(enabled ? ACCENT : SECONDARY_TEXT);
        row.setOnClickListener(view -> {
            boolean next = !isEnabled(key);
            setEnabled(key, next);
            value.setText(next ? "On" : "Off");
            value.setTextColor(next ? ACCENT : SECONDARY_TEXT);
        });
        rows.addView(row, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, host.dp(48)));
    }

    private boolean isEnabled(String key) {
        return "audio_recording".equals(key)
                ? host.isAudioRecordingEnabled() : host.isToggleEnabled(key);
    }

    private void setEnabled(String key, boolean enabled) {
        host.setToggleEnabled(key, enabled);
    }

    private LinearLayout createRow(String label, String value, int heightDp, boolean arrow) {
        LinearLayout row = new LinearLayout(activity);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(host.dp(8), 0, host.dp(8), 0);
        row.setBackgroundResource(R.drawable.workspace_menu_row_background);
        row.setClickable(true);
        row.setFocusable(true);

        TextView name = text(label, 14f, PRIMARY_TEXT);
        name.setSingleLine(true);
        name.setEllipsize(TextUtils.TruncateAt.END);
        row.addView(name, new LinearLayout.LayoutParams(
                0, host.dp(heightDp), 1f));

        if (value != null && !value.isEmpty()) {
            TextView selected = text(value, arrow ? 22f : 14f,
                    arrow ? ACCENT : SECONDARY_TEXT);
            selected.setSingleLine(true);
            selected.setEllipsize(TextUtils.TruncateAt.END);
            selected.setGravity(Gravity.CENTER_VERTICAL | Gravity.END);
            selected.setMinWidth(host.dp(arrow ? 24 : 38));
            row.addView(selected, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, host.dp(heightDp)));
        }
        return row;
    }

    private void addInformation(LinearLayout rows, String title, String detail) {
        LinearLayout block = new LinearLayout(activity);
        block.setOrientation(LinearLayout.VERTICAL);
        block.setPadding(host.dp(8), host.dp(9), host.dp(8), host.dp(9));

        TextView heading = text(title, 13f, ACCENT);
        TextView description = text(detail, 12f, SECONDARY_TEXT);
        description.setPadding(0, host.dp(4), 0, 0);
        description.setLineSpacing(host.dp(2), 1f);

        block.addView(heading);
        block.addView(description);
        rows.addView(block, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));
    }

    private TextView text(String value, float sizeSp, int color) {
        TextView view = new TextView(activity);
        view.setText(value);
        view.setTextSize(TypedValue.COMPLEX_UNIT_SP, sizeSp);
        view.setTextColor(color);
        view.setIncludeFontPadding(false);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            int minSize = Math.min(10, (int) sizeSp);
            view.setAutoSizeTextTypeUniformWithConfiguration(
                    minSize, (int) sizeSp, 1, TypedValue.COMPLEX_UNIT_SP);
        }
        return view;
    }

    private int menuPanelWidth() {
        // Sony's global settings panel uses a fixed 228dp column rather than
        // inheriting the narrower control-column width from the camera screen.
        int preferredWidth = host.dp(228f);
        int screenWidth = activity.getResources().getDisplayMetrics().widthPixels;
        return Math.min(preferredWidth, Math.max(0, screenWidth - host.dp(10f)));
    }

    private int menuPanelHeight() {
        View settings = activity.findViewById(R.id.settings_panel);
        int height = settings == null ? 0 : settings.getHeight();
        if (height <= 0) {
            View workspace = activity.findViewById(R.id.right_workspace);
            View actions = activity.findViewById(R.id.capture_actions);
            height = workspace == null ? 0 : workspace.getHeight();
            if (actions != null) height -= actions.getHeight();
        }
        return height > 0 ? height : ViewGroup.LayoutParams.MATCH_PARENT;
    }

    private interface SectionBuilder {
        void build(LinearLayout section);
    }
}
