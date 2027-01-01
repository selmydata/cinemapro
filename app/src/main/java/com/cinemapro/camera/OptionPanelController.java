package com.cinemapro.camera;

import android.app.Activity;
import android.graphics.Color;
import android.view.Gravity;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.util.Locale;
import java.util.function.Consumer;

/** Builds the shared in-workspace option selector without owning camera state. */
final class OptionPanelController {
    interface Host {
        int dp(float value);
        String panelChoiceDescription(String title, String choice);
        String currentPanelChoice(String title, String[] choices, String fallback);
        boolean hasActiveOptionPanel();
        void setActivePanelSelected(String value);
        void refresh();
        void cancelOptionPanel();
        void closeOptionPanel();
    }

    private final Activity activity;
    private final Host host;

    OptionPanelController(Activity activity, Host host) {
        this.activity = activity;
        this.host = host;
    }

    LinearLayout create(String title, String[] choices, String[] details, String original,
            Consumer<String> result) {
        LinearLayout panel = new SwipeDismissLayout(activity, host::cancelOptionPanel);
        panel.setOrientation(LinearLayout.VERTICAL);
        panel.setBackgroundColor(Color.rgb(16, 17, 20));
        panel.setPadding(host.dp(8), host.dp(3), host.dp(8), host.dp(5));

        LinearLayout header = new LinearLayout(activity);
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.setOrientation(LinearLayout.HORIZONTAL);
        TextView back = panelText("‹", 27, "#E8B64C");
        back.setGravity(Gravity.CENTER);
        back.setOnClickListener(v -> host.cancelOptionPanel());
        header.addView(back, new LinearLayout.LayoutParams(host.dp(34), host.dp(36)));
        TextView heading = panelText(title.toUpperCase(Locale.US), 12, "#E8E8E8");
        heading.setLetterSpacing(0.06f);
        header.addView(heading, new LinearLayout.LayoutParams(0, host.dp(36), 1));
        panel.addView(header);

        ScrollView list = new ScrollView(activity);
        list.setFillViewport(false);
        list.setOverScrollMode(View.OVER_SCROLL_NEVER);
        LinearLayout rows = new LinearLayout(activity);
        rows.setOrientation(LinearLayout.VERTICAL);
        for (int index = 0; index < choices.length; index++) {
            final String choice = choices[index];
            String detail = details != null && index < details.length && details[index] != null
                    ? details[index] : host.panelChoiceDescription(title, choice);
            LinearLayout row = new LinearLayout(activity);
            row.setTag(choice);
            row.setOrientation(LinearLayout.VERTICAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(host.dp(9), host.dp(5), host.dp(7), host.dp(5));

            LinearLayout titleLine = new LinearLayout(activity);
            titleLine.setGravity(Gravity.CENTER_VERTICAL);
            titleLine.setOrientation(LinearLayout.HORIZONTAL);
            boolean selected = choice.equals(original);
            TextView label = panelText(choice, 12, selected ? "#E8B64C" : "#D5D6D8");
            label.setMaxLines(1);
            label.setEllipsize(android.text.TextUtils.TruncateAt.END);
            titleLine.addView(label, new LinearLayout.LayoutParams(0, -2, 1));
            TextView marker = panelText(selected ? "●" : "○", 9,
                    selected ? "#E8B64C" : "#656A70");
            marker.setGravity(Gravity.CENTER);
            titleLine.addView(marker, new LinearLayout.LayoutParams(host.dp(18), -2));
            row.addView(titleLine);

            if ("FRAME RATE".equals(title)) {
                TextView subline = panelText(detail, 8, "#858A90");
                subline.setMaxLines(1);
                subline.setEllipsize(android.text.TextUtils.TruncateAt.END);
                row.addView(subline);
            }

            row.setBackgroundColor(selected ? Color.rgb(5, 6, 7) : Color.TRANSPARENT);
            if ("LENS DISCOVERY".equals(title)) {
                final String cameraSpecification = detail;
                row.setOnLongClickListener(v -> {
                    new android.app.AlertDialog.Builder(activity)
                            .setTitle(choice + " · CAMERA2")
                            .setMessage(cameraSpecification == null || cameraSpecification.trim().isEmpty()
                                    ? "Detailed Camera2 characteristics are unavailable for this camera."
                                    : cameraSpecification)
                            .setPositiveButton("CLOSE", null)
                            .show();
                    return true;
                });
            }
            row.setOnClickListener(v -> {
                if (result != null) result.accept(choice);
                if (!host.hasActiveOptionPanel()) return;
                host.refresh();
                String appliedChoice = host.currentPanelChoice(title, choices, choice);
                host.setActivePanelSelected(appliedChoice);
                updateRowSelection(rows, appliedChoice);
            });
            rows.addView(row, new LinearLayout.LayoutParams(-1, -2));
            View divider = new View(activity);
            divider.setBackgroundColor(Color.rgb(42, 44, 47));
            rows.addView(divider, new LinearLayout.LayoutParams(-1, host.dp(1)));
        }
        list.addView(rows);
        panel.addView(list, new LinearLayout.LayoutParams(-1, 0, 1));

        LinearLayout footer = new LinearLayout(activity);
        footer.setGravity(Gravity.CENTER_VERTICAL);
        footer.setOrientation(LinearLayout.HORIZONTAL);
        TextView cancel = panelButton("CANCEL");
        cancel.setOnClickListener(v -> host.cancelOptionPanel());
        TextView set = panelButton("SET");
        set.setTextColor(Color.parseColor("#E8B64C"));
        set.setOnClickListener(v -> host.closeOptionPanel());
        LinearLayout.LayoutParams cancelParams = new LinearLayout.LayoutParams(0, host.dp(40), 1);
        cancelParams.setMargins(host.dp(2), host.dp(5), host.dp(2), 0);
        footer.addView(cancel, cancelParams);
        LinearLayout.LayoutParams setParams = new LinearLayout.LayoutParams(0, host.dp(40), 1);
        setParams.setMargins(host.dp(2), host.dp(5), host.dp(2), 0);
        footer.addView(set, setParams);
        panel.addView(footer);
        return panel;
    }

    private void updateRowSelection(LinearLayout rows, String selected) {
        for (int i = 0; i < rows.getChildCount(); i++) {
            View child = rows.getChildAt(i);
            if (!(child instanceof LinearLayout) || child.getTag() == null) continue;
            LinearLayout row = (LinearLayout) child;
            boolean active = selected.equals(String.valueOf(row.getTag()));
            row.setBackgroundColor(active ? Color.rgb(5, 6, 7) : Color.TRANSPARENT);
            LinearLayout titleLine = (LinearLayout) row.getChildAt(0);
            TextView label = (TextView) titleLine.getChildAt(0);
            TextView marker = (TextView) titleLine.getChildAt(1);
            label.setTextColor(Color.parseColor(active ? "#E8B64C" : "#D5D6D8"));
            marker.setText(active ? "●" : "○");
            marker.setTextColor(Color.parseColor(active ? "#E8B64C" : "#656A70"));
        }
    }

    private TextView panelText(String text, int size, String color) {
        TextView view = new TextView(activity);
        view.setText(text);
        view.setTextSize(size);
        view.setTextColor(Color.parseColor(color));
        return view;
    }

    private TextView panelButton(String text) {
        TextView view = panelText(text, 11, "#BFC1C4");
        view.setGravity(Gravity.CENTER);
        view.setBackgroundColor(Color.rgb(5, 6, 7));
        return view;
    }
}
