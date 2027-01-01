package com.cinemapro.camera;

import android.app.Activity;
import android.graphics.Color;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;

/** Builds the project-name editor panel; persistence and workspace ownership stay with the host. */
final class ProjectSettingsPanel {
    interface Host {
        int dp(float value);
        String currentProjectName();
        void cancelOptionPanel();
        void closeOptionPanel();
        void saveProjectName(String value);
    }

    private final Activity activity;
    private final OptionPanelController textStyles;
    private final Host host;

    ProjectSettingsPanel(Activity activity, OptionPanelController textStyles, Host host) {
        this.activity = activity;
        this.textStyles = textStyles;
        this.host = host;
    }

    LinearLayout create() {
        LinearLayout panel = new SwipeDismissLayout(activity, host::cancelOptionPanel);
        panel.setOrientation(LinearLayout.VERTICAL);
        panel.setBackgroundColor(Color.rgb(16, 17, 20));
        panel.setPadding(host.dp(8), host.dp(3), host.dp(8), host.dp(5));

        LinearLayout header = new LinearLayout(activity);
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.setOrientation(LinearLayout.HORIZONTAL);
        TextView back = textStyles.panelText("‹", 27, "#E8B64C");
        back.setGravity(Gravity.CENTER);
        back.setOnClickListener(v -> host.closeOptionPanel());
        header.addView(back, new LinearLayout.LayoutParams(host.dp(34), host.dp(36)));
        TextView title = textStyles.panelText("PROJECT SETTINGS", 12, "#E8E8E8");
        header.addView(title, new LinearLayout.LayoutParams(0, host.dp(36), 1));
        panel.addView(header);

        TextView label = textStyles.panelText("PROJECT NAME", 8, "#858A90");
        label.setPadding(host.dp(8), host.dp(8), 0, host.dp(4));
        panel.addView(label);

        EditText name = new EditText(activity);
        name.setSingleLine(true);
        name.setTextSize(14);
        name.setTextColor(Color.parseColor("#E8E8E8"));
        name.setHintTextColor(Color.parseColor("#777C82"));
        name.setHint("Enter project name");
        name.setPadding(host.dp(8), host.dp(4), host.dp(8), host.dp(4));
        name.setBackgroundColor(Color.rgb(5, 6, 7));
        name.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_SENTENCES);
        name.setText(host.currentProjectName());
        panel.addView(name, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, host.dp(48)));

        View spacer = new View(activity);
        panel.addView(spacer, new LinearLayout.LayoutParams(-1, 0, 1));
        LinearLayout footer = new LinearLayout(activity);
        footer.setOrientation(LinearLayout.HORIZONTAL);

        TextView cancel = textStyles.panelButton("CANCEL");
        cancel.setOnClickListener(v -> host.closeOptionPanel());
        TextView set = textStyles.panelButton("SET");
        set.setTextColor(Color.parseColor("#E8B64C"));
        set.setOnClickListener(v -> {
            String value = name.getText().toString().trim();
            if (value.isEmpty()) value = "PROJECT 01";
            host.saveProjectName(value);
        });

        LinearLayout.LayoutParams cancelParams = new LinearLayout.LayoutParams(0, host.dp(40), 1);
        cancelParams.setMargins(host.dp(2), host.dp(5), host.dp(2), 0);
        footer.addView(cancel, cancelParams);
        LinearLayout.LayoutParams setParams = new LinearLayout.LayoutParams(0, host.dp(40), 1);
        setParams.setMargins(host.dp(2), host.dp(5), host.dp(2), 0);
        footer.addView(set, setParams);
        panel.addView(footer);
        return panel;
    }
}
