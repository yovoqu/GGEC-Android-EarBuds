package com.yovo.biz_ggec_record.internal.rtsp;

import android.content.Context;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.view.Surface;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import org.videolan.libvlc.LibVLC;
import org.videolan.libvlc.Media;
import org.videolan.libvlc.MediaPlayer;
import org.videolan.libvlc.interfaces.IVLCVout;

import java.util.ArrayList;

/**
 * LibVLC RTSP 预览：支持无 fmtp SDP 的 RTSP 码流，输出到外部 {@link Surface}。
 */
public final class RtspPreview {

    public interface Listener {
        void onError(@NonNull String message);

        void onPlaying();
    }

    private final Context appContext;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());

    @Nullable
    private volatile Listener listener;
    @Nullable
    private LibVLC libVLC;
    @Nullable
    private MediaPlayer mediaPlayer;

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
        mainHandler.post(() -> attachSurfaceOnMain(surface));
    }

    public void stop() {
        mainHandler.post(this::stopOnMain);
    }

    private void startOnMain(@NonNull String url, @Nullable Surface surface) {
        stopOnMain();
        ArrayList<String> options = new ArrayList<>();
        // 公网/跨网 RTSP 常拦 UDP：强制 RTP-over-RTSP（TCP 交织）提高连通率。
        options.add("--rtsp-tcp");
        options.add("--network-caching=300");
        LibVLC vlc = new LibVLC(appContext, options);
        MediaPlayer player = new MediaPlayer(vlc);
        player.setEventListener(event -> {
            Listener l = listener;
            if (l == null) {
                return;
            }
            if (event.type == MediaPlayer.Event.Playing) {
                l.onPlaying();
            } else if (event.type == MediaPlayer.Event.EncounteredError) {
                l.onError("RTSP 播放失败");
            }
        });
        libVLC = vlc;
        mediaPlayer = player;
        attachSurfaceOnMain(surface);

        Media media = new Media(vlc, Uri.parse(url));
        media.setHWDecoderEnabled(true, false);
        media.addOption(":rtsp-tcp");
        media.addOption(":network-caching=300");
        player.setMedia(media);
        media.release();
        player.play();
    }

    private void attachSurfaceOnMain(@Nullable Surface surface) {
        if (mediaPlayer == null) {
            return;
        }
        IVLCVout vlcVout = mediaPlayer.getVLCVout();
        if (vlcVout.areViewsAttached()) {
            vlcVout.detachViews();
        }
        if (surface != null && surface.isValid()) {
            vlcVout.setVideoSurface(surface, null);
            vlcVout.attachViews();
        }
    }

    private void stopOnMain() {
        if (mediaPlayer != null) {
            mediaPlayer.setEventListener(null);
            mediaPlayer.stop();
            IVLCVout vlcVout = mediaPlayer.getVLCVout();
            if (vlcVout.areViewsAttached()) {
                vlcVout.detachViews();
            }
            mediaPlayer.release();
            mediaPlayer = null;
        }
        if (libVLC != null) {
            libVLC.release();
            libVLC = null;
        }
    }
}
