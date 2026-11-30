package com.yovo.biz_ggec_record.internal.rtsp;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.view.Surface;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.media3.common.MediaItem;
import androidx.media3.common.PlaybackException;
import androidx.media3.common.Player;
import androidx.media3.exoplayer.ExoPlayer;
import androidx.media3.exoplayer.rtsp.RtspMediaSource;

/**
 * Media3 RTSP 预览：主线程 ExoPlayer，输出到外部 {@link Surface}。
 */
public final class RtspPreview {

    private static final String TAG = "RtspPreview";

    public interface Listener {
        void onError(@NonNull String message);

        void onPlaying();
    }

    private final Context appContext;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());

    @Nullable
    private volatile Listener listener;
    @Nullable
    private ExoPlayer player;

    public RtspPreview(@NonNull Context context) {
        Context app = context.getApplicationContext();
        this.appContext = app != null ? app : context;
    }

    public void setListener(@Nullable Listener listener) {
        this.listener = listener;
    }

    public void start(@NonNull String url, @Nullable Surface surface) {
        mainHandler.post(() -> startOnMain(url, surface));
    }

    public void setSurface(@Nullable Surface surface) {
        mainHandler.post(() -> {
            if (player != null) {
                player.setVideoSurface(surface);
            }
        });
    }

    public void stop() {
        mainHandler.post(this::stopOnMain);
    }

    private void startOnMain(@NonNull String url, @Nullable Surface surface) {
        stopOnMain();
        ExoPlayer exo = new ExoPlayer.Builder(appContext).build();
        exo.addListener(new Player.Listener() {
            @Override
            public void onPlaybackStateChanged(int playbackState) {
                Log.i(TAG, "playbackState=" + playbackState);
                if (playbackState == Player.STATE_READY) {
                    Listener l = listener;
                    if (l != null) {
                        l.onPlaying();
                    }
                }
            }

            @Override
            public void onPlayerError(@NonNull PlaybackException error) {
                Log.e(TAG, "playerError code=" + error.errorCode
                        + " msg=" + error.getMessage(), error);
                Listener l = listener;
                if (l != null) {
                    String message = error.getMessage();
                    l.onError(message != null && !message.isEmpty()
                            ? message
                            : "RTSP 播放失败");
                }
            }
        });
        MediaItem item = MediaItem.fromUri(url);
        // 公网/跨网 RTSP 常拦 UDP；强制 RTP-over-RTSP（TCP 交织）提高连通率。
        RtspMediaSource source = new RtspMediaSource.Factory()
                .setForceUseRtpTcp(true)
                .setTimeoutMs(15_000L)
                .createMediaSource(item);
        exo.setMediaSource(source);
        if (surface != null && surface.isValid()) {
            exo.setVideoSurface(surface);
        }
        exo.prepare();
        exo.setPlayWhenReady(true);
        player = exo;
    }

    private void stopOnMain() {
        if (player != null) {
            player.release();
            player = null;
        }
    }
}