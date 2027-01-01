package com.cinemapro.camera;

import android.content.Context;
import android.content.SharedPreferences;

/** Persists app-level project and audio preferences shared across camera controllers. */
final class CameraSettingsStore {
    private static final String PREFS = "cinema_camera_settings";
    private static final String PREF_PROJECT_NAME = "project_name";
    private static final String PREF_AUDIO_ENABLED = "audio_enabled";
    private static final String DEFAULT_PROJECT_NAME = "PROJECT 01";

    private final SharedPreferences preferences;

    CameraSettingsStore(Context context) {
        preferences = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    SharedPreferences preferences() {
        return preferences;
    }

    String projectName() {
        return preferences.getString(PREF_PROJECT_NAME, DEFAULT_PROJECT_NAME);
    }

    void setProjectName(String value) {
        preferences.edit().putString(PREF_PROJECT_NAME, value).apply();
    }

    boolean audioRecordingEnabled() {
        return preferences.getBoolean(PREF_AUDIO_ENABLED, true);
    }

    void setAudioRecordingEnabled(boolean enabled) {
        preferences.edit().putBoolean(PREF_AUDIO_ENABLED, enabled).apply();
    }

    boolean menuToggleEnabled(String key) {
        return preferences.getBoolean("menu_toggle_" + key, false);
    }

    void setMenuToggleEnabled(String key, boolean enabled) {
        preferences.edit().putBoolean("menu_toggle_" + key, enabled).apply();
    }
}
