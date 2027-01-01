package com.cinemapro.camera;

import android.app.Activity;
import android.graphics.Color;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.util.function.Consumer;

/** Coordinates temporary workspace panels, selection rollback, and project-menu navigation. */
final class WorkspacePanelController implements OptionPanelController.Host, ProjectSettingsPanel.Host {
    interface Host {
        Activity activity();
        int dp(float value);
        String currentControlValue(String title);
        String currentPanelChoice(String title, String[] choices, String fallback);
        String panelChoiceDescription(String title, String choice);
        void refresh();
        String isoSelection();
        String shutterSelection();
        void restoreExposureSelection(String iso, String shutter);
        String projectName();
        void persistProjectName(String value);
        boolean isAudioRecordingEnabled();
        void setAudioRecordingEnabled(boolean enabled);
        void showClips();
        void toggleFrameLines();
    }

    private final Activity activity;
    private final Host host;
    private final OptionPanelController optionPanelController;
    private final ProjectSettingsPanel projectSettingsPanel;

    private LinearLayout activeOptionPanel;
    private String activePanelOriginal;
    private String activePanelSelected;
    private String activePanelIso;
    private String activePanelShutter;
    private boolean restoringOptionPanel;
    private Consumer<String> activePanelResult;

    WorkspacePanelController(Host host) {
        this.host = host;
        activity = host.activity();
        optionPanelController = new OptionPanelController(activity, this);
        projectSettingsPanel = new ProjectSettingsPanel(activity, optionPanelController, this);
    }

    void showOptionPanel(String title, String[] choices, String original, Consumer<String> result) {
        showOptionPanel(title, choices, null, original, result);
    }

    void showOptionPanel(String title, String[] choices, String[] details,
            String original, Consumer<String> result) {
        LinearLayout workspace = activity.findViewById(R.id.right_workspace);
        ScrollView settings = activity.findViewById(R.id.settings_panel);
        LinearLayout actions = activity.findViewById(R.id.capture_actions);
        if (activeOptionPanel != null) workspace.removeView(activeOptionPanel);
        activePanelOriginal = original;
        activePanelSelected = original;
        activePanelIso = host.isoSelection();
        activePanelShutter = host.shutterSelection();
        activePanelResult = result;
        settings.setVisibility(View.GONE);
        activeOptionPanel = optionPanelController.create(title, choices, details, original, result);
        workspace.addView(activeOptionPanel, workspace.indexOfChild(actions),
                new LinearLayout.LayoutParams(-1, 0, 3.15f));
    }

    void showMenu() {
        String[] choices = new String[]{
                "PROJECT SETTINGS", "CINEMA LIBRARY", "FRAME LINES", "AUDIO RECORDING"
        };
        String[] details = new String[]{
                "Rename the active recording project",
                "Browse captured video clips and frame grabs",
                "Show or hide the viewfinder composition guides",
                host.isAudioRecordingEnabled()
                        ? "Microphone input is enabled" : "Microphone input is disabled"
        };
        showOptionPanel("PROJECT MENU", choices, details, "", value -> {
            closeOptionPanel();
            if ("PROJECT SETTINGS".equals(value)) showProject();
            else if ("CINEMA LIBRARY".equals(value)) host.showClips();
            else if ("FRAME LINES".equals(value)) host.toggleFrameLines();
            else if ("AUDIO RECORDING".equals(value)) showAudioSettings();
        });
    }

    void showProject() {
        if (activeOptionPanel != null) closeOptionPanel();
        LinearLayout workspace = activity.findViewById(R.id.right_workspace);
        ScrollView settings = activity.findViewById(R.id.settings_panel);
        LinearLayout actions = activity.findViewById(R.id.capture_actions);
        settings.setVisibility(View.GONE);
        activeOptionPanel = projectSettingsPanel.create();
        workspace.addView(activeOptionPanel, workspace.indexOfChild(actions),
                new LinearLayout.LayoutParams(-1, 0, 3.15f));
    }

    boolean onBackPressed() {
        if (activeOptionPanel == null) return false;
        cancelOptionPanel();
        return true;
    }

    boolean hasActivePanel() {
        return activeOptionPanel != null;
    }

    boolean isRestoringOptionPanel() {
        return restoringOptionPanel;
    }

    private void showAudioSettings() {
        String[] choices = new String[]{"MICROPHONE ON", "MICROPHONE OFF"};
        String[] details = new String[]{
                "Include microphone audio in new video clips",
                "Record video without audio input"
        };
        String original = host.isAudioRecordingEnabled() ? choices[0] : choices[1];
        showOptionPanel("AUDIO RECORDING", choices, details, original, value ->
                host.setAudioRecordingEnabled(choices[0].equals(value)));
    }

    @Override public int dp(float value) {
        return host.dp(value);
    }

    @Override public String currentPanelChoice(String title, String[] choices, String fallback) {
        return host.currentPanelChoice(title, choices, fallback);
    }

    @Override public String panelChoiceDescription(String title, String choice) {
        return host.panelChoiceDescription(title, choice);
    }

    @Override public void refresh() {
        host.refresh();
    }

    @Override public void cancelOptionPanel() {
        restoringOptionPanel = true;
        if (activePanelResult != null && activePanelOriginal != null && !activePanelOriginal.isEmpty()) {
            if (!activePanelOriginal.equals(activePanelSelected)) {
                activePanelResult.accept(activePanelOriginal);
            }
            if (!host.isoSelection().equals(activePanelIso)
                    || !host.shutterSelection().equals(activePanelShutter)) {
                host.restoreExposureSelection(activePanelIso, activePanelShutter);
            }
        }
        restoringOptionPanel = false;
        closeOptionPanel();
    }

    @Override public boolean hasActiveOptionPanel() {
        return activeOptionPanel != null;
    }

    @Override public void setActivePanelSelected(String value) {
        activePanelSelected = value;
    }

    @Override public void closeOptionPanel() {
        LinearLayout workspace = activity.findViewById(R.id.right_workspace);
        ScrollView settings = activity.findViewById(R.id.settings_panel);
        if (activeOptionPanel != null) workspace.removeView(activeOptionPanel);
        activeOptionPanel = null;
        activePanelResult = null;
        activePanelOriginal = null;
        activePanelSelected = null;
        activePanelIso = null;
        activePanelShutter = null;
        settings.setVisibility(View.VISIBLE);
        host.refresh();
    }

    @Override public String currentProjectName() {
        return host.projectName();
    }

    @Override public void saveProjectName(String value) {
        host.persistProjectName(value);
        closeOptionPanel();
    }
}
