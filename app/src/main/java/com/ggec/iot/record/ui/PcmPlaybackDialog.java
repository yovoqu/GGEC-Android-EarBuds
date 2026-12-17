package com.ggec.iot.record.ui;

import android.animation.ObjectAnimator;
import android.app.Activity;
import android.app.Dialog;
import android.graphics.Color;
import android.graphics.drawable.ColorDrawable;
import android.os.Handler;
import android.os.Looper;
import android.view.LayoutInflater;
import android.view.View;
import android.view.Window;
import android.view.animation.LinearInterpolator;
import android.widget.ProgressBar;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.appcompat.app.AlertDialog;

import com.ggec.iot.R;
import com.ggec.iot.domain.record.model.PendantMediaItem;
import com.ggec.iot.platform.device.AndroidPcmPlayback;
import com.ggec.iot.ui.design.AppTokens;
import com.ggec.iot.ui.design.motion.AppMotion;
import com.google.android.material.button.MaterialButton;

import java.util.Locale;

/**
 * PCM 播放弹窗：点击音频格子弹起，显示文件名/大小/进度/时间，可停止或播放完成后重播。
 * 关闭弹窗即停止播放。
 */
public final class PcmPlaybackDialog {

    private static final long TICK_MS = 500L;

    private final Activity activity;
    private final PendantMediaItem item;
    private final AndroidPcmPlayback playback;
    @Nullable
    private final Runnable onDismissed;

    private final Dialog dialog;
    private final ProgressBar progressBar;
    private final TextView currentView;
    private final TextView totalView;
    private final TextView statusView;
    private final MaterialButton actionButton;
    private final Handler timerHandler = new Handler(Looper.getMainLooper());
    private final Runnable timerTick = this::refreshProgress;
    @Nullable
    private ObjectAnimator progressAnimator;

    private long durationMs;
    private boolean completed;
    private boolean dismissed;

    @Nullable
    public static PcmPlaybackDialog show(@NonNull Activity activity,
                                         @NonNull PendantMediaItem item,
                                         @NonNull AndroidPcmPlayback playback,
                                         @Nullable Runnable onDismissed) {
        PcmPlaybackDialog dialog = new PcmPlaybackDialog(activity, item, playback, onDismissed);
        dialog.open();
        return dialog;
    }

    private PcmPlaybackDialog(@NonNull Activity activity,
                              @NonNull PendantMediaItem item,
                              @NonNull AndroidPcmPlayback playback,
                              @Nullable Runnable onDismissed) {
        this.activity = activity;
        this.item = item;
        this.playback = playback;
        this.onDismissed = onDismissed;

        View content = LayoutInflater.from(activity).inflate(R.layout.dialog_pcm_playback, null);
        TextView nameView = content.findViewById(R.id.pcm_playback_name);
        TextView metaView = content.findViewById(R.id.pcm_playback_meta);
        progressBar = content.findViewById(R.id.pcm_playback_progress);
        currentView = content.findViewById(R.id.pcm_playback_time_current);
        totalView = content.findViewById(R.id.pcm_playback_time_total);
        statusView = content.findViewById(R.id.pcm_playback_status);
        actionButton = content.findViewById(R.id.pcm_playback_action);

        nameView.setText(item.fileName());
        metaView.setText(activity.getString(R.string.record_pcm_playback_meta,
                formatSize(item.sizeBytes())));

        AlertDialog alertDialog = new AlertDialog.Builder(activity).setView(content).create();
        dialog = alertDialog;
        dialog.setOnDismissListener(d -> handleDismiss());
        dialog.setCanceledOnTouchOutside(false);
        Window window = dialog.getWindow();
        if (window != null) {
            window.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
        }

        View closeBtn = content.findViewById(R.id.pcm_playback_close);
        closeBtn.setOnClickListener(v -> dialog.dismiss());
        AppMotion.attachPressFeedback(closeBtn, AppTokens.PRESS_SCALE_BUTTON);
        AppMotion.attachPressFeedback(actionButton, AppTokens.PRESS_SCALE_PILL);
        actionButton.setOnClickListener(v -> {
            if (completed) {
                startPlay();
            } else {
                dialog.dismiss();
            }
        });
    }

    private void open() {
        dialog.show();
        startPlay();
    }

    private void startPlay() {
        completed = false;
        cancelProgressAnimation();
        actionButton.setText(R.string.record_pcm_playback_stop);
        statusView.setText(R.string.record_pcm_playback_playing);
        progressBar.setProgress(0);
        currentView.setText("00:00");
        playback.play(item.absolutePath(), 16_000, 2,
                () -> activity.runOnUiThread(this::onPlaybackCompleted));
        durationMs = playback.durationMs();
        totalView.setText(formatTime(durationMs));
        timerHandler.removeCallbacks(timerTick);
        refreshProgress();
    }

    private void refreshProgress() {
        if (dismissed || completed) {
            return;
        }
        long position = Math.min(playback.positionMs(), durationMs);
        if (durationMs > 0) {
            animateProgressTo((int) (position * 100 / durationMs));
        }
        currentView.setText(formatTime(position));
        timerHandler.removeCallbacks(timerTick);
        timerHandler.postDelayed(timerTick, TICK_MS);
    }

    private void onPlaybackCompleted() {
        if (dismissed) {
            return;
        }
        completed = true;
        timerHandler.removeCallbacks(timerTick);
        animateProgressTo(100);
        currentView.setText(formatTime(durationMs));
        totalView.setText(formatTime(durationMs));
        statusView.setText(R.string.record_pcm_playback_completed);
        actionButton.setText(R.string.record_pcm_playback_replay);
    }

    private void handleDismiss() {
        if (dismissed) {
            return;
        }
        dismissed = true;
        cancelProgressAnimation();
        timerHandler.removeCallbacks(timerTick);
        playback.stop();
        if (onDismissed != null) {
            onDismissed.run();
        }
    }

    private void animateProgressTo(int target) {
        int clamped = Math.max(0, Math.min(100, target));
        cancelProgressAnimation();
        int current = progressBar.getProgress();
        if (current == clamped) {
            return;
        }
        ObjectAnimator anim = ObjectAnimator.ofInt(progressBar, "progress", current, clamped);
        anim.setDuration(Math.min(TICK_MS, 240L));
        anim.setInterpolator(new LinearInterpolator());
        progressAnimator = anim;
        anim.start();
    }

    private void cancelProgressAnimation() {
        if (progressAnimator != null) {
            progressAnimator.cancel();
            progressAnimator = null;
        }
    }

    public void dismiss() {
        if (dialog.isShowing()) {
            dialog.dismiss();
        }
    }

    @NonNull
    private static String formatTime(long millis) {
        long sec = Math.max(0L, millis) / 1000L;
        return String.format(Locale.US, "%02d:%02d", sec / 60, sec % 60);
    }

    @NonNull
    private static String formatSize(long bytes) {
        if (bytes < 1024) {
            return bytes + " B";
        }
        if (bytes < 1024 * 1024) {
            return String.format(Locale.US, "%.1f KB", bytes / 1024.0);
        }
        return String.format(Locale.US, "%.2f MB", bytes / (1024.0 * 1024.0));
    }
}
