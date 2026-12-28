package com.yovo.biz_ggec_record.internal.rtsp;

import android.content.Context;
import android.net.ConnectivityManager;
import android.net.LinkAddress;
import android.net.LinkProperties;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.view.Surface;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.yovo.biz_ggec_record.provider.lib_common.log.RecordLog;

import org.videolan.libvlc.LibVLC;
import org.videolan.libvlc.Media;
import org.videolan.libvlc.MediaPlayer;
import org.videolan.libvlc.interfaces.IVLCVout;

import java.net.Inet4Address;
import java.net.InetAddress;
import java.util.ArrayList;

/**
 * LibVLC RTSP 预览：支持无 fmtp SDP 的 RTSP 码流，输出到外部 {@link Surface}。
 */
public final class RtspPreview {

    private static final String TAG = "RtspPreview";

    /** RTSP 低延迟验证：网络缓存 200ms（300 → 200 → 原 1000）。 */
    private static final int NETWORK_CACHING_MS = 200;

    /** 硬解优先：有 MediaCodec 硬解就用硬解，没有则走 ffmpeg 软解。 */
    private static final boolean HW_DECODE_ENABLED = true;

    /**
     * force=true 才会真的尝试硬解：libvlc 3 的 {@code setHWDecoderEnabled} 在机型不在其硬解清单里、
     * 且 force=false 时会直接产出 {@code :codec=all}（纯软解）。
     * force=true 产出 {@code :codec=mediacodec_ndk,mediacodec_jni,iomx,all}：先试硬解，
     * 打开失败自动回落 {@code all} 软解；机型被明确判定无硬解时仍是 {@code :codec=all}。
     */
    private static final boolean HW_DECODE_FORCE = true;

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
    private int windowWidth;
    private int windowHeight;
    private boolean processNetworkBound;

    public RtspPreview(@NonNull Context context) {
        Context app = context.getApplicationContext();
        this.appContext = app != null ? app : context;
    }

    public void setListener(@Nullable Listener listener) {
        this.listener = listener;
    }

    public void start(@NonNull String url, @Nullable Surface surface) {
        start(url, surface, windowWidth, windowHeight);
    }

    public void start(@NonNull String url, @Nullable Surface surface, int width, int height) {
        mainHandler.post(() -> startOnMain(url, surface, width, height));
    }

    public void setSurface(@Nullable Surface surface) {
        setSurface(surface, windowWidth, windowHeight);
    }

    public void setSurface(@Nullable Surface surface, int width, int height) {
        mainHandler.post(() -> {
            windowWidth = Math.max(0, width);
            windowHeight = Math.max(0, height);
            attachSurfaceOnMain(surface);
        });
    }

    public void stop() {
        mainHandler.post(this::stopOnMain);
    }

    private void startOnMain(@NonNull String url, @Nullable Surface surface, int width, int height) {
        stopOnMain();
        windowWidth = Math.max(0, width);
        windowHeight = Math.max(0, height);
        boolean surfaceOk = surface != null && surface.isValid();
        boolean lan = isPrivateLanUrl(url);
        RecordLog.i(TAG, "start url=" + url
                + " surfaceOk=" + surfaceOk
                + " window=" + windowWidth + "x" + windowHeight
                + " lan=" + lan);
        // 双网卡（WiFi 局域网 + 蜂窝）时 LibVLC/live555 常选错路由，报 no valid IP。
        bindProcessToLanWifiIfNeeded(url);

        ArrayList<String> options = new ArrayList<>();
        // 局域网优先默认 UDP（与多数 VLC 桌面默认一致）；跨网再强制 TCP。
        if (!lan) {
            options.add("--rtsp-tcp");
        }
        options.add("--network-caching=" + NETWORK_CACHING_MS);
        LibVLC vlc = new LibVLC(appContext, options);
        MediaPlayer player = new MediaPlayer(vlc);
        player.setEventListener(event -> {
            if (event.type == MediaPlayer.Event.Opening) {
                RecordLog.i(TAG, "vlc event=Opening");
            } else if (event.type == MediaPlayer.Event.Buffering) {
                RecordLog.i(TAG, "vlc event=Buffering buffering=" + event.getBuffering());
            } else if (event.type == MediaPlayer.Event.Playing) {
                RecordLog.i(TAG, "vlc event=Playing -> onPlaying callback");
                Listener l = listener;
                if (l != null) {
                    l.onPlaying();
                }
            } else if (event.type == MediaPlayer.Event.Vout) {
                RecordLog.i(TAG, "vlc event=Vout count=" + event.getVoutCount());
            } else if (event.type == MediaPlayer.Event.EncounteredError) {
                RecordLog.e(TAG, "vlc event=EncounteredError");
                Listener l = listener;
                if (l != null) {
                    l.onError("RTSP 播放失败");
                }
            } else if (event.type == MediaPlayer.Event.EndReached) {
                RecordLog.w(TAG, "vlc event=EndReached");
            }
        });
        libVLC = vlc;
        mediaPlayer = player;
        attachSurfaceOnMain(surface);

        Media media = new Media(vlc, Uri.parse(url));
        media.addOption(":network-caching=" + NETWORK_CACHING_MS);
        if (!lan) {
            media.addOption(":rtsp-tcp");
        }
        // 有硬解用硬解（MediaCodec），机型/编码不支持时由 libvlc 自动回落 ffmpeg 软解。
        media.setHWDecoderEnabled(HW_DECODE_ENABLED, HW_DECODE_FORCE);
        RecordLog.i(TAG, "media options lan=" + lan
                + " hwDecoder=" + HW_DECODE_ENABLED + " force=" + HW_DECODE_FORCE);
        player.setMedia(media);
        media.release();
        player.play();
        RecordLog.i(TAG, "play() called");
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
            // TextureView 场景必须告知窗口尺寸，否则常见 Playing 但黑屏。
            if (windowWidth > 0 && windowHeight > 0) {
                vlcVout.setWindowSize(windowWidth, windowHeight);
            }
            vlcVout.attachViews();
            RecordLog.i(TAG, "attachSurface ok window=" + windowWidth + "x" + windowHeight);
        } else {
            RecordLog.w(TAG, "attachSurface skipped: surface null/invalid");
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
        unbindProcessNetwork();
    }

    /**
     * 把进程流量绑到能到达 RTSP 主机的 Wi‑Fi，避免蜂窝成为默认路由导致 live555 报 no valid IP。
     */
    private void bindProcessToLanWifiIfNeeded(@NonNull String url) {
        String host = hostOf(url);
        if (host == null || host.isEmpty()) {
            return;
        }
        ConnectivityManager cm =
                (ConnectivityManager) appContext.getSystemService(Context.CONNECTIVITY_SERVICE);
        if (cm == null) {
            return;
        }
        InetAddress target = null;
        try {
            target = InetAddress.getByName(host);
        } catch (Exception e) {
            RecordLog.w(TAG, "resolve host failed: " + host);
        }
        Network matched = null;
        Network anyWifi = null;
        Network[] networks = cm.getAllNetworks();
        for (Network network : networks) {
            NetworkCapabilities caps = cm.getNetworkCapabilities(network);
            if (caps == null || !caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) {
                continue;
            }
            if (anyWifi == null) {
                anyWifi = network;
            }
            if (!(target instanceof Inet4Address)) {
                continue;
            }
            LinkProperties props = cm.getLinkProperties(network);
            if (props == null) {
                continue;
            }
            for (LinkAddress linkAddress : props.getLinkAddresses()) {
                InetAddress local = linkAddress.getAddress();
                if (!(local instanceof Inet4Address)) {
                    continue;
                }
                int prefix = linkAddress.getPrefixLength();
                if (sameSubnet((Inet4Address) local, (Inet4Address) target, prefix)) {
                    matched = network;
                    RecordLog.i(TAG, "matched wifi local=" + local.getHostAddress()
                            + "/" + prefix + " target=" + target.getHostAddress());
                    break;
                }
            }
            if (matched != null) {
                break;
            }
        }
        Network bind = matched != null ? matched : anyWifi;
        if (bind == null) {
            RecordLog.w(TAG, "no wifi network to bind");
            return;
        }
        boolean ok = cm.bindProcessToNetwork(bind);
        processNetworkBound = ok;
        RecordLog.i(TAG, "bindProcessToNetwork ok=" + ok
                + " matchedSubnet=" + (matched != null));
    }

    private void unbindProcessNetwork() {
        if (!processNetworkBound) {
            return;
        }
        ConnectivityManager cm =
                (ConnectivityManager) appContext.getSystemService(Context.CONNECTIVITY_SERVICE);
        if (cm != null) {
            cm.bindProcessToNetwork(null);
            RecordLog.i(TAG, "bindProcessToNetwork cleared");
        }
        processNetworkBound = false;
    }

    private static boolean isPrivateLanUrl(@NonNull String url) {
        String host = hostOf(url);
        if (host == null || host.isEmpty()) {
            return false;
        }
        try {
            InetAddress addr = InetAddress.getByName(host);
            return addr.isSiteLocalAddress() || addr.isLinkLocalAddress();
        } catch (Exception e) {
            return host.startsWith("192.168.")
                    || host.startsWith("10.")
                    || host.startsWith("172.");
        }
    }

    @Nullable
    private static String hostOf(@NonNull String url) {
        try {
            return Uri.parse(url).getHost();
        } catch (Exception e) {
            return null;
        }
    }

    private static boolean sameSubnet(
            @NonNull Inet4Address local, @NonNull Inet4Address remote, int prefixLength) {
        if (prefixLength <= 0 || prefixLength > 32) {
            return false;
        }
        int mask = prefixLength == 32 ? 0xFFFFFFFF : (~0 << (32 - prefixLength));
        byte[] a = local.getAddress();
        byte[] b = remote.getAddress();
        int la = ((a[0] & 0xFF) << 24) | ((a[1] & 0xFF) << 16)
                | ((a[2] & 0xFF) << 8) | (a[3] & 0xFF);
        int ra = ((b[0] & 0xFF) << 24) | ((b[1] & 0xFF) << 16)
                | ((b[2] & 0xFF) << 8) | (b[3] & 0xFF);
        return (la & mask) == (ra & mask);
    }
}
