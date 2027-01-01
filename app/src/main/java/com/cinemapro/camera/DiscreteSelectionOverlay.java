package com.cinemapro.camera;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.Dialog;
import android.graphics.Color;
import android.graphics.drawable.ColorDrawable;
import android.view.Gravity;
import android.view.View;
import android.view.Window;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.util.Locale;
import java.util.function.Consumer;

/**
 * Reusable, UI-only selector for discrete camera settings.
 *
 * It deliberately has no dependency on Camera2 or Camera4. The caller owns
 * the selection callback and decides how the chosen value is applied.
 */
final class DiscreteSelectionOverlay {
    private final Activity activity;
    private final String title;
    private final String[] choices;
    private final String[] details;
    private final String selected;
    private final Consumer<String> onSelected;

    DiscreteSelectionOverlay(Activity activity, String title, String[] choices,
            String[] details, String selected, Consumer<String> onSelected) {
        this.activity = activity;
        this.title = title == null ? "" : title;
        this.choices = choices == null ? new String[0] : choices.clone();
        this.details = details == null ? null : details.clone();
        this.selected = selected == null ? "" : selected;
        this.onSelected = onSelected;
    }

    void show() {
        if (activity.isFinishing() || choices.length == 0) return;

        Dialog dialog = new Dialog(activity, android.R.style.Theme_Translucent_NoTitleBar_Fullscreen);
        FrameLayout backdrop = new FrameLayout(activity);
        backdrop.setBackgroundColor(Color.TRANSPARENT);
        backdrop.setClickable(true);
        backdrop.setOnClickListener(view -> dialog.dismiss());

        LinearLayout panel = new LinearLayout(activity);
        panel.setOrientation(LinearLayout.VERTICAL);
        panel.setPadding(dp(10), dp(6), dp(10), dp(8));
        panel.setBackground(new ColorDrawable(Color.rgb(16, 17, 20)));
        panel.setElevation(dp(12));
        panel.setClickable(true);
        panel.setOnClickListener(view -> { });

        android.util.DisplayMetrics metrics = activity.getResources().getDisplayMetrics();
        int screenWidth = metrics.widthPixels;
        int screenHeight = metrics.heightPixels;
        int availableWidth = Math.max(dp(220), screenWidth - dp(32));
        int availableHeight = Math.max(dp(132), screenHeight - dp(28));
        boolean landscape = screenWidth > screenHeight;

        int panelWidth;
        if (landscape) {
            panelWidth = Math.min(availableWidth,
                    Math.min(dp(440), Math.max(dp(260), (int) (screenWidth * 0.68f))));
        } else {
            panelWidth = Math.min(availableWidth, dp(560));
        }
        int panelHeight = Math.min(availableHeight, dp(620));

        LinearLayout header = new LinearLayout(activity);
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setPadding(dp(7), 0, dp(2), 0);

        TextView heading = text(title.toUpperCase(Locale.US), 13, "#E8E8E8");
        heading.setLetterSpacing(0.06f);
        heading.setMaxLines(1);
        heading.setEllipsize(android.text.TextUtils.TruncateAt.END);
        header.addView(heading, new LinearLayout.LayoutParams(0, dp(42), 1f));

        TextView close = text("×", 24, "#E8B64C");
        close.setGravity(Gravity.CENTER);
        close.setContentDescription("Close selector");
        close.setOnClickListener(view -> dialog.dismiss());
        header.addView(close, new LinearLayout.LayoutParams(dp(38), dp(42)));
        panel.addView(header);

        View topDivider = new View(activity);
        topDivider.setBackgroundColor(Color.rgb(47, 49, 53));
        panel.addView(topDivider, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(1)));

        ScrollView list = new ScrollView(activity);
        list.setFillViewport(false);
        list.setClipToPadding(false);
        list.setVerticalScrollBarEnabled(true);
        list.setScrollBarStyle(View.SCROLLBARS_INSIDE_OVERLAY);
        list.setScrollbarFadingEnabled(true);
        list.setOverScrollMode(View.OVER_SCROLL_IF_CONTENT_SCROLLS);

        LinearLayout rows = new LinearLayout(activity);
        rows.setOrientation(LinearLayout.VERTICAL);
        View selectedRow = null;

        for (int index = 0; index < choices.length; index++) {
            final String choice = choices[index];
            final String detail = details != null && index < details.length
                    ? details[index] : null;
            boolean isSelected = choice.equals(selected);

            LinearLayout row = new LinearLayout(activity);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(dp(11), dp(6), dp(8), dp(6));
            row.setMinimumHeight(dp(detail == null || detail.trim().isEmpty() ? 46 : 56));
            row.setBackgroundColor(isSelected
                    ? Color.rgb(30, 33, 37) : Color.TRANSPARENT);
            row.setClickable(true);
            row.setFocusable(true);
            row.setContentDescription(choice + (isSelected ? ", selected" : ""));

            LinearLayout copy = new LinearLayout(activity);
            copy.setOrientation(LinearLayout.VERTICAL);
            copy.setGravity(Gravity.CENTER_VERTICAL);

            TextView label = text(choice, 13, isSelected ? "#E8B64C" : "#E8E8E8");
            label.setMaxLines(1);
            label.setEllipsize(android.text.TextUtils.TruncateAt.END);
            copy.addView(label, new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));

            if (detail != null && !detail.trim().isEmpty()) {
                TextView description = text(detail, 9, "#858A90");
                description.setMaxLines(2);
                description.setEllipsize(android.text.TextUtils.TruncateAt.END);
                LinearLayout.LayoutParams descriptionParams = new LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
                descriptionParams.topMargin = dp(2);
                copy.addView(description, descriptionParams);
            }
            row.addView(copy, new LinearLayout.LayoutParams(0,
                    LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

            TextView marker = text(isSelected ? "✓" : "", 16,
                    isSelected ? "#E8B64C" : "#656A70");
            marker.setGravity(Gravity.CENTER);
            row.addView(marker, new LinearLayout.LayoutParams(dp(26),
                    LinearLayout.LayoutParams.MATCH_PARENT));

            row.setOnClickListener(view -> {
                dialog.dismiss();
                if (onSelected != null) onSelected.accept(choice);
            });

            if ("LENS DISCOVERY".equalsIgnoreCase(title)) {
                final String cameraSpecification = detail;
                row.setOnLongClickListener(view -> {
                    new AlertDialog.Builder(activity)
                            .setTitle(choice + " · CAMERA2")
                            .setMessage(cameraSpecification == null || cameraSpecification.trim().isEmpty()
                                    ? "Detailed Camera2 characteristics are unavailable for this camera."
                                    : cameraSpecification)
                            .setPositiveButton("CLOSE", null)
                            .show();
                    return true;
                });
            }

            rows.addView(row, new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));

            View divider = new View(activity);
            divider.setBackgroundColor(Color.rgb(42, 44, 47));
            rows.addView(divider, new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, dp(1)));

            if (isSelected) selectedRow = row;
        }

        list.addView(rows, new ScrollView.LayoutParams(
                ScrollView.LayoutParams.MATCH_PARENT, ScrollView.LayoutParams.WRAP_CONTENT));
        panel.addView(list, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f));

        FrameLayout.LayoutParams panelParams = new FrameLayout.LayoutParams(
                panelWidth, panelHeight, Gravity.CENTER);
        int inset = dp(12);
        panelParams.setMargins(inset, inset, inset, inset);
        backdrop.addView(panel, panelParams);
        dialog.setContentView(backdrop);
        dialog.setCancelable(true);
        dialog.setCanceledOnTouchOutside(false);
        dialog.show();

        Window window = dialog.getWindow();
        if (window != null) {
            window.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
            window.addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND);
            WindowManager.LayoutParams attributes = window.getAttributes();
            attributes.dimAmount = 0.58f;
            window.setAttributes(attributes);
            window.setGravity(Gravity.CENTER);
            window.setLayout(WindowManager.LayoutParams.MATCH_PARENT,
                    WindowManager.LayoutParams.MATCH_PARENT);
        }

        if (selectedRow != null) {
            View target = selectedRow;
            list.post(() -> {
                int rowTop = target.getTop();
                int rowBottom = target.getBottom();
                int viewport = list.getHeight();
                if (rowTop < list.getScrollY()) {
                    list.scrollTo(0, rowTop);
                } else if (rowBottom > list.getScrollY() + viewport) {
                    list.scrollTo(0, Math.max(0, rowBottom - viewport));
                }
            });
        }
    }

    private TextView text(String value, int sizeSp, String color) {
        TextView view = new TextView(activity);
        view.setText(value);
        view.setTextSize(sizeSp);
        view.setTextColor(Color.parseColor(color));
        return view;
    }

    private int dp(float value) {
        return (int) (value * activity.getResources().getDisplayMetrics().density + 0.5f);
    }
}
