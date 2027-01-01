package com.cinemapro.camera;

import android.app.Activity;
import android.content.Intent;
import android.content.IntentFilter;
import android.os.SystemClock;
import android.os.Handler;
import android.widget.TextView;

import java.util.Locale;

/** Renders camera HUD readouts and the record-button label from activity state. */
final class CameraReadoutController {
    interface Host {
        void onReadoutTick();
        boolean isRecordingForReadout();
    }

    private final Activity activity;
    private final Host host;
    private final Handler tickerHandler = new Handler();
    private final Runnable ticker = new Runnable() {
        @Override public void run() {
            host.onReadoutTick();
            if (host.isRecordingForReadout()) tickerHandler.postDelayed(this, 200L);
        }
    };

    CameraReadoutController(Activity activity, Host host) {
        this.activity = activity;
        this.host = host;
    }

    void startTicker() {
        tickerHandler.removeCallbacks(ticker);
        tickerHandler.post(ticker);
    }

    void stopTicker() {
        tickerHandler.removeCallbacks(ticker);
    }

    void render(boolean recording, long recordingStartedAtMs, int fps, String clipNumber) {
        long elapsedMs = recording ? SystemClock.elapsedRealtime() - recordingStartedAtMs : 0L;
        updateTimecode(elapsedMs, fps);

        TextView hdr = activity.findViewById(R.id.hdr_readout);
        if (hdr != null) hdr.setText("HDR OFF");

        TextView codec = activity.findViewById(R.id.codec_readout);
        if (codec != null) codec.setText("H.264");

        TextView batteryText = activity.findViewById(R.id.battery_readout);
        if (batteryText != null) {
            Intent battery = activity.registerReceiver(null,
                    new IntentFilter(Intent.ACTION_BATTERY_CHANGED));
            if (battery != null) {
                int level = battery.getIntExtra("level", -1);
                int scale = battery.getIntExtra("scale", 100);
                batteryText.setText(level >= 0 && scale > 0
                        ? "BAT " + (level * 100 / scale) + "%" : "BAT --");
            } else {
                batteryText.setText("BAT --");
            }
        }

        TextView memory = activity.findViewById(R.id.memory_readout);
        if (memory != null) {
            Runtime runtime = Runtime.getRuntime();
            long usedMb = (runtime.totalMemory() - runtime.freeMemory()) / (1024L * 1024L);
            memory.setText("APP " + usedMb + "MB");
        }

        TextView clip = activity.findViewById(R.id.clip_number);
        if (clip != null && clipNumber != null) clip.setText(clipNumber);
    }

    void updateRecordButton(boolean recording) {
        TextView button = activity.findViewById(R.id.record_button);
        button.setText(recording ? "STOP" : "REC");
        button.setContentDescription(recording ? "Stop recording" : "Start recording");
    }

    private void updateTimecode(long elapsedMs, int fps) {
        TextView timecode = activity.findViewById(R.id.timecode_text);
        if (timecode == null) return;
        int selectedFps = Math.max(1, fps);
        long totalFrames = elapsedMs * selectedFps / 1000L;
        long totalSeconds = totalFrames / selectedFps;
        int frames = (int) (totalFrames % selectedFps);
        long hours = totalSeconds / 3600L;
        long minutes = (totalSeconds / 60L) % 60L;
        long seconds = totalSeconds % 60L;
        timecode.setText(String.format(Locale.US, "%02d:%02d:%02d:%02d",
                hours, minutes, seconds, frames));
    }
}
