package com.cinemapro.camera;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import android.Manifest;
import android.content.ContentValues;
import android.content.ContentResolver;
import android.content.Context;
import android.graphics.Bitmap;
import android.net.Uri;
import android.os.Environment;
import android.os.SystemClock;
import android.provider.MediaStore;
import android.util.Log;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.test.core.app.ActivityScenario;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import androidx.test.rule.GrantPermissionRule;

import org.junit.Rule;
import org.junit.Test;
import org.junit.runner.RunWith;

import java.io.ByteArrayOutputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicBoolean;

@RunWith(AndroidJUnit4.class)
public final class WorkspaceMenuScreenshotTest {
    private static final String TAG = "WorkspaceMenuShotCI";

    @Rule
    public final GrantPermissionRule appPermissions = GrantPermissionRule.grant(
            Manifest.permission.CAMERA,
            Manifest.permission.RECORD_AUDIO);

    @Test(timeout = 180000L)
    public void capturesMenuExperimentalAndTutorialStates() throws Exception {
        Log.i(TAG, "Starting menu screenshot interaction test");
        android.app.Instrumentation instrumentation =
                InstrumentationRegistry.getInstrumentation();
        ScreenshotCollector screenshots = new ScreenshotCollector(instrumentation);

        try (ActivityScenario<MainActivity> scenario =
                     ActivityScenario.launch(MainActivity.class)) {
            SystemClock.sleep(150L);
            screenshots.capture("00-camera-workspace");
            Log.i(TAG, "Captured initial workspace");

            scenario.onActivity(activity -> {
                View button = activity.findViewById(R.id.menu_button);
                assertNotNull("Menu button is missing", button);
                assertTrue("Menu button did not accept a click", button.performClick());
            });
            awaitMenu(scenario, "Menu");
            Log.i(TAG, "Global menu opened");

            scenario.onActivity(activity -> {
                View overlay = menuOverlay(activity);
                assertNotNull("Global menu overlay was not created", overlay);
                View panel = overlay.findViewWithTag("workspace-menu-panel");
                assertNotNull("Sony-style right panel is missing", panel);

                int densityWidth = Math.round(228f
                        * activity.getResources().getDisplayMetrics().density);
                int screenWidth = activity.getResources().getDisplayMetrics().widthPixels;
                int expectedWidth = Math.min(densityWidth, Math.max(0,
                        screenWidth - Math.round(10f
                                * activity.getResources().getDisplayMetrics().density)));
                assertEquals("Menu should use the Sony 228dp panel width",
                        expectedWidth, panel.getWidth());

                assertRow(overlay, "menu_action_open_project", "Open project");
                assertRow(overlay, "menu_action_cinema_library", "Cinema Library");
                assertRow(overlay, "menu_toggle_stabilizer", "Stabilizer");
                assertRow(overlay, "menu_toggle_metered_manual", "Metered manual");
                assertRow(overlay, "menu_action_frame_lines", "Frame lines");
                assertRow(overlay, "menu_toggle_grid_lines", "Grid lines");
                assertRow(overlay, "menu_toggle_level", "Level");
                assertRow(overlay, "menu_action_level_calibration", "Level calibration");
                assertRow(overlay, "menu_toggle_wind_filter", "Intelligent wind filter");
                assertRow(overlay, "menu_toggle_audio_recording", "Audio recording");
                assertRow(overlay, "menu_action_tutorial", "Tutorial");
                assertRow(overlay, "menu_action_experimental", "Experimental");
            });
            screenshots.capture("01-global-menu");
            Log.i(TAG, "Captured global menu");

            scenario.onActivity(activity -> {
                View row = requiredTag(menuOverlay(activity), "menu_toggle_grid_lines");
                TextView value = valueView(row);
                assertEquals("Off", value.getText().toString());
                assertTrue("Grid-lines row did not accept a click", row.performClick());
                assertEquals("On", value.getText().toString());
            });
            screenshots.capture("02-menu-grid-lines-on");
            Log.i(TAG, "Captured grid-line toggle");

            scenario.onActivity(activity -> {
                View experimental = requiredTag(menuOverlay(activity),
                        "menu_action_experimental");
                assertTrue("Experimental row did not accept a click",
                        experimental.performClick());
            });
            awaitMenu(scenario, "Experimental");
            scenario.onActivity(activity -> {
                View overlay = menuOverlay(activity);
                assertRow(overlay, "menu_toggle_full_sensor_framing",
                        "Full sensor framing");
            });
            screenshots.capture("03-experimental-menu");
            Log.i(TAG, "Captured Experimental page");

            scenario.onActivity(activity -> {
                View row = requiredTag(menuOverlay(activity),
                        "menu_toggle_full_sensor_framing");
                TextView value = valueView(row);
                assertEquals("Off", value.getText().toString());
                assertTrue("Full-sensor toggle did not accept a click", row.performClick());
                assertEquals("On", value.getText().toString());
            });
            screenshots.capture("04-experimental-toggle-on");
            Log.i(TAG, "Captured full-sensor toggle");

            instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK);
            SystemClock.sleep(120L);
            awaitMenu(scenario, "Menu");
            screenshots.capture("05-back-to-main-menu");
            Log.i(TAG, "Captured back navigation");

            scenario.onActivity(activity -> {
                View tutorial = requiredTag(menuOverlay(activity), "menu_action_tutorial");
                assertTrue("Tutorial row did not accept a click", tutorial.performClick());
            });
            awaitMenu(scenario, "Tutorial");
            screenshots.capture("06-tutorial-page");
            Log.i(TAG, "Captured Tutorial page");

            instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK);
            SystemClock.sleep(120L);
            awaitMenu(scenario, "Menu");
            screenshots.capture("07-tutorial-back-to-menu");
            Log.i(TAG, "Captured Tutorial back navigation");

            scenario.onActivity(activity -> {
                View overlay = menuOverlay(activity);
                assertNotNull(overlay);
                View outside = overlay.findViewWithTag("workspace-menu-dismiss-surface");
                assertNotNull("Outside-dismiss surface is missing", outside);
                assertTrue("Outside-dismiss surface did not accept a click",
                        outside.performClick());
                assertNull("Tapping outside did not dismiss the menu",
                        menuOverlay(activity));
            });
            screenshots.capture("08-menu-dismissed");
            Log.i(TAG, "Captured dismissed menu");
        } finally {
            screenshots.finish();
            Log.i(TAG, "Published all screenshots and index");
        }
    }

    private static void awaitMenu(ActivityScenario<MainActivity> scenario, String title)
            throws Exception {
        long deadline = SystemClock.elapsedRealtime() + 5000L;
        AtomicBoolean ready = new AtomicBoolean(false);
        while (SystemClock.elapsedRealtime() < deadline && !ready.get()) {
            scenario.onActivity(activity -> {
                View overlay = menuOverlay(activity);
                View heading = overlay == null ? null
                        : overlay.findViewWithTag("workspace-menu-title");
                View panel = overlay == null ? null
                        : overlay.findViewWithTag("workspace-menu-panel");
                ready.set(heading instanceof TextView
                        && title.contentEquals(((TextView) heading).getText())
                        && panel != null && panel.getWidth() > 0);
            });
            if (!ready.get()) Thread.sleep(100L);
        }
        assertTrue("Menu page did not become visible: " + title, ready.get());
    }

    private static View menuOverlay(MainActivity activity) {
        View content = activity.findViewById(android.R.id.content);
        return content instanceof ViewGroup
                ? ((ViewGroup) content).findViewWithTag("workspace-menu-overlay") : null;
    }

    private static View requiredTag(View root, String tag) {
        View result = root == null ? null : root.findViewWithTag(tag);
        assertNotNull("Missing UI element tag: " + tag, result);
        return result;
    }

    private static void assertRow(View overlay, String tag, String label) {
        View row = requiredTag(overlay, tag);
        assertTrue("Row label is missing: " + label,
                containsText(row, label));
    }

    private static boolean containsText(View root, String target) {
        if (root instanceof TextView
                && target.contentEquals(((TextView) root).getText())) return true;
        if (root instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) root;
            for (int i = 0; i < group.getChildCount(); i++) {
                if (containsText(group.getChildAt(i), target)) return true;
            }
        }
        return false;
    }

    private static TextView valueView(View row) {
        assertTrue("Menu toggle row is not a LinearLayout", row instanceof LinearLayout);
        LinearLayout layout = (LinearLayout) row;
        assertTrue("Menu toggle value is missing", layout.getChildCount() >= 2);
        View value = layout.getChildAt(1);
        assertTrue("Menu toggle value is not a TextView", value instanceof TextView);
        return (TextView) value;
    }

    private static final class ScreenshotCollector {
        private final android.app.Instrumentation instrumentation;
        private final ContentResolver resolver;
        private final List<String> index = new ArrayList<>();
        private int sequence;

        ScreenshotCollector(android.app.Instrumentation instrumentation) {
            this.instrumentation = instrumentation;
            Context context = instrumentation.getTargetContext();
            resolver = context.getContentResolver();
        }

        void capture(String label) throws Exception {
            // Do not wait for an idle message queue: a live camera preview can
            // keep frame callbacks pending continuously while remaining healthy.
            SystemClock.sleep(120L);
            Bitmap bitmap = instrumentation.getUiAutomation().takeScreenshot();
            assertNotNull("Android could not capture screenshot: " + label, bitmap);
            assertTrue("Screenshot should be landscape: " + label,
                    bitmap.getWidth() > bitmap.getHeight());
            assertTrue("Screenshot dimensions are too small: " + label,
                    bitmap.getWidth() >= 720 && bitmap.getHeight() >= 360);

            String filename = String.format(Locale.US, "%02d-%s.png",
                    sequence++, safeName(label));
            ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            try {
                assertTrue("PNG encoding failed: " + filename,
                        bitmap.compress(Bitmap.CompressFormat.PNG, 100, bytes));
            } finally {
                bitmap.recycle();
            }
            publish(filename, "image/png", bytes.toByteArray(), true);
            index.add(filename + "\t" + label);
        }

        void finish() throws Exception {
            StringBuilder manifest = new StringBuilder("file\tinteraction\n");
            for (String entry : index) manifest.append(entry).append('\n');
            publish("index.tsv", "text/tab-separated-values",
                    manifest.toString().getBytes(StandardCharsets.UTF_8), false);
        }

        private void publish(String filename, String mimeType, byte[] data, boolean image)
                throws Exception {
            ContentValues values = new ContentValues();
            values.put(MediaStore.MediaColumns.DISPLAY_NAME, filename);
            values.put(MediaStore.MediaColumns.MIME_TYPE, mimeType);
            values.put(MediaStore.MediaColumns.RELATIVE_PATH, image
                    ? Environment.DIRECTORY_PICTURES + "/CinemaPro-CI"
                    : Environment.DIRECTORY_DOWNLOADS + "/CinemaPro-CI");
            values.put(MediaStore.MediaColumns.IS_PENDING, 1);

            Uri collection = image
                    ? MediaStore.Images.Media.EXTERNAL_CONTENT_URI
                    : MediaStore.Downloads.EXTERNAL_CONTENT_URI;
            Uri uri = resolver.insert(collection, values);
            assertNotNull("MediaStore rejected screenshot artifact: " + filename, uri);
            try (OutputStream output = resolver.openOutputStream(uri, "w")) {
                assertNotNull("Could not open screenshot artifact: " + filename, output);
                output.write(data);
                output.flush();
            }

            ContentValues ready = new ContentValues();
            ready.put(MediaStore.MediaColumns.IS_PENDING, 0);
            assertTrue("Could not publish screenshot artifact: " + filename,
                    resolver.update(uri, ready, null, null) > 0);
        }

        private static String safeName(String label) {
            return label.toLowerCase(Locale.US).replaceAll("[^a-z0-9]+", "-")
                    .replaceAll("^-|-$", "");
        }
    }
}
