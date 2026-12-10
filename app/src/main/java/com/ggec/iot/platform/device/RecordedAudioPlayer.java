package com.ggec.iot.platform.device;

import android.content.Context;
import android.media.AudioAttributes;
import android.media.MediaPlayer;
import android.os.Handler;
import android.os.Looper;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.util.Locale;

/**
 * 已下载录音的本地播放器（platform）。UI 只传文件路径，不接触 java.io。
 *
 * <p>自适应：{@code .pcm} 裸流（16 kHz/双声道/16-bit）用 {@link AndroidPcmPlayback}；
 * 其余（{@code .wav/.mp3/.ogg(opus)/.m4a}）用 {@link MediaPlayer}。</p>
 */
public final class RecordedAudioPlayer {

    public interface Listener {
        /** 播放自然结束或被停止后的回调（主线程）。 */
        void onFinished();
    }

    private final Context context;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());

    @Nullable
    private MediaPlayer mediaPlayer;
    @Nullable
    private AndroidPcmPlayback pcmPlayer;
    @Nullable
    private String currentPath;

    public RecordedAudioPlayer(@NonNull Context context) {
        this.context = context.getApplicationContext();
    }

    public void play(@NonNull String path, @Nullable Listener onFinished) {
        stop();
        if (path.isEmpty()) {
            notifyFinished(onFinished);
            return;
        }
        currentPath = path;
        if (path.toLowerCase(Locale.US).endsWith(".pcm")) {
            AndroidPcmPlayback pcm = new AndroidPcmPlayback(context);
            pcmPlayer = pcm;
            pcm.play(path, 16_000, 2, () -> {
                if (pcmPlayer == pcm) {
                    pcmPlayer = null;
                }
                pcm.release();
                notifyFinished(onFinished);
            });
        } else {
            playMedia(path, onFinished);
        }
    }

    private void playMedia(@NonNull String path, @Nullable Listener onFinished) {
        try {
            MediaPlayer mp = new MediaPlayer();
            mp.setAudioAttributes(new AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                    .build());
            mp.setDataSource(path);
            mp.setOnCompletionListener(player -> notifyFinished(onFinished));
            mp.setOnErrorListener((player, what, extra) -> {
                notifyFinished(onFinished);
                return true;
            });
            mp.prepare();
            mp.start();
            mediaPlayer = mp;
        } catch (Exception e) {
            notifyFinished(onFinished);
        }
    }

    public void stop() {
        if (mediaPlayer != null) {
            try {
                mediaPlayer.stop();
            } catch (IllegalStateException ignored) {
                // already stopped
            }
            mediaPlayer.release();
            mediaPlayer = null;
        }
        if (pcmPlayer != null) {
            pcmPlayer.stop();
            pcmPlayer.release();
            pcmPlayer = null;
        }
        currentPath = null;
    }

    public boolean isPlaying(@NonNull String path) {
        return currentPath != null && currentPath.equals(path);
    }

    public void release() {
        stop();
    }

    private void notifyFinished(@Nullable Listener onFinished) {
        mainHandler.post(() -> {
            currentPath = null;
            if (onFinished != null) {
                onFinished.onFinished();
            }
        });
    }
}
