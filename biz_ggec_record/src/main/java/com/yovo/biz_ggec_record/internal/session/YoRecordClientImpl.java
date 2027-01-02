package com.yovo.biz_ggec_record.internal.session;

import android.content.Context;
import android.media.MediaFormat;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.provider.Settings;
import android.view.Surface;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.yovo.biz_ggec_record.api.RecordConnectionObserver;
import com.yovo.biz_ggec_record.api.RecordControl;
import com.yovo.biz_ggec_record.api.RecordDevice;
import com.yovo.biz_ggec_record.api.RecordMediaDownloadObserver;
import com.yovo.biz_ggec_record.api.RecordSessionObserver;
import com.yovo.biz_ggec_record.api.YoRecordClient;
import com.yovo.biz_ggec_record.internal.audio.AudioStreamDecoder;
import com.yovo.biz_ggec_record.internal.download.HttpUrlConnectionFetcher;
import com.yovo.biz_ggec_record.internal.download.MediaDownloadManager;
import com.yovo.biz_ggec_record.internal.download.OggOpusToPcmConverter;
import com.yovo.biz_ggec_record.internal.media.MediaFrame;
import com.yovo.biz_ggec_record.internal.media.PendantMediaProtocol;
import com.yovo.biz_ggec_record.internal.media.PendantMediaRecorder;
import com.yovo.biz_ggec_record.internal.variant.RecordVariantBindings;
import com.yovo.biz_ggec_record.internal.mux.AvRecorder;
import com.yovo.biz_ggec_record.internal.protocol.BfCodec;
import com.yovo.biz_ggec_record.internal.protocol.BfDecoded;
import com.yovo.biz_ggec_record.internal.protocol.BfFlags;
import com.yovo.biz_ggec_record.internal.protocol.BfFrame;
import com.yovo.biz_ggec_record.internal.protocol.BfMediaDemuxer;
import com.yovo.biz_ggec_record.internal.protocol.RecordCommandTable.Biz;
import com.yovo.biz_ggec_record.internal.protocol.RecordCommandTable;
import com.yovo.biz_ggec_record.internal.protocol.RecordErrorCode;
import com.yovo.biz_ggec_record.provider.lib_common.log.RecordFault;
import com.yovo.biz_ggec_record.internal.protocol.aicmd.AiCommandCodec;
import com.yovo.biz_ggec_record.internal.protocol.aicmd.AiCommandParser;
import com.yovo.biz_ggec_record.internal.protocol.basecmd.BaseCommandCodec;
import com.yovo.biz_ggec_record.internal.protocol.basecmd.BaseCommandParser;
import com.yovo.biz_ggec_record.internal.protocol.cameracmd.CameraCommandCodec;
import com.yovo.biz_ggec_record.internal.protocol.cameracmd.CameraCommandParser;
import com.yovo.biz_ggec_record.internal.protocol.customcmd.CustomCommandCodec;
import com.yovo.biz_ggec_record.internal.protocol.customcmd.CustomCommandParser;
import com.yovo.biz_ggec_record.internal.protocol.otacmd.OtaCommandCodec;
import com.yovo.biz_ggec_record.internal.protocol.devcmd.DevCommandCodec;
import com.yovo.biz_ggec_record.internal.protocol.devcmd.DevCommandParser;
import com.yovo.biz_ggec_record.internal.protocol.model.RecordAiModels;
import com.yovo.biz_ggec_record.internal.protocol.model.RecordCameraModels;
import com.yovo.biz_ggec_record.internal.protocol.model.RecordCustomModels;
import com.yovo.biz_ggec_record.internal.protocol.model.RecordDevModels;
import com.yovo.biz_ggec_record.internal.protocol.model.RecordWifiModels;
import com.yovo.biz_ggec_record.internal.protocol.wificmd.WifiCommandCodec;
import com.yovo.biz_ggec_record.internal.protocol.wificmd.WifiCommandParser;
import com.yovo.biz_ggec_record.internal.rtsp.RtspControlParser;
import com.yovo.biz_ggec_record.internal.rtsp.RtspPreview;
import com.yovo.biz_ggec_record.internal.video.VideoStreamDecoder;
import com.yovo.biz_ggec_record.model.RecordAiSessionState;
import com.yovo.biz_ggec_record.model.RecordAudioCodec;
import com.yovo.biz_ggec_record.model.RecordAvParams;
import com.yovo.biz_ggec_record.model.RecordAvStatus;
import com.yovo.biz_ggec_record.model.RecordConnectionState;
import com.yovo.biz_ggec_record.model.RecordDeviceInfo;
import com.yovo.biz_ggec_record.model.RecordDeviceRecordStatus;
import com.yovo.biz_ggec_record.model.RecordLinkStats;
import com.yovo.biz_ggec_record.model.RecordPhotoFailure;
import com.yovo.biz_ggec_record.model.RecordPreviewMode;
import com.yovo.biz_ggec_record.model.RecordVideoCodec;
import com.yovo.biz_ggec_record.model.RecordWifiStatus;
import com.yovo.biz_ggec_record.provider.lib_bluetooth.YoBleRecordLink;
import com.yovo.biz_ggec_record.provider.lib_common.log.RecordLog;
import com.yovo.lib_ggec_audio.record.AudioCodecProviderPort;
import com.yovo.lib_ggec_audio.record.RecordFileName;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Record 会话实现：连接后硬解播放 + 旁路 MP4 录制。
 */
public final class YoRecordClientImpl implements YoRecordClient {

    private static final String TAG = "YoRecordClientImpl";
    private static final long STATS_INTERVAL_MS = 1_000L;
    private static final long PROTOCOL_CMD_TIMEOUT_MS = 2_000L;
    /** 停流后连续静默这么久才进入确认轮。 */
    private static final long AV_STOP_QUIET_MS = 1_500L;
    /** 停流后至少等待这么久才允许关盘（覆盖设备处理 Stop + BLE 末包）。 */
    private static final long AV_STOP_MIN_MS = 2_500L;
    /** 停流后最长等待。 */
    private static final long AV_STOP_DRAIN_MAX_MS = 8_000L;
    /** AI 纯流式停流短静默收尾参数：避免硬杀解码器丢掉最后语音音节。 */
    private static final long AI_STOP_QUIET_MS = 250L;
    private static final long AI_STOP_MIN_MS = 300L;
    private static final long AI_STOP_DRAIN_MAX_MS = 800L;
    /** 自治短开 AV 拍照停流收敛上限，防止 AVStatus(0) 丢失导致状态卡死。 */
    private static final long TRANSIENT_PHOTO_STOP_TIMEOUT_MS = 3_000L;
    /** READY 之后自动协商一次的 MTU（避开连接初始化阶段，那时协商会被拒回 23）。 */
    private static final int READY_AUTO_MTU = 512;

    private final Context appContext;
    private final YoBleRecordLink link;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final VideoStreamDecoder videoDecoder = new VideoStreamDecoder();
    private final AudioStreamDecoder audioDecoder = new AudioStreamDecoder();
    private final AvRecorder avRecorder = new AvRecorder();
    private final PendantMediaRecorder pendantMedia;
    private final RtspPreview rtspPreview;
    private final Object pipelineLock = new Object();
    private volatile boolean rtspMode;
    @NonNull
    private volatile String rtspUrl = "";

    @Nullable
    private volatile RecordConnectionObserver connectionObserver;
    private final CopyOnWriteArrayList<RecordConnectionObserver> connectionObservers =
            new CopyOnWriteArrayList<>();
    @Nullable
    private volatile RecordSessionObserver sessionObserver;
    private final CopyOnWriteArrayList<RecordSessionObserver> sessionObservers =
            new CopyOnWriteArrayList<>();
    private final CopyOnWriteArrayList<RecordControl.Listener> controlListeners =
            new CopyOnWriteArrayList<>();
    private final CopyOnWriteArrayList<RecordControl.EventListener> controlEventListeners =
            new CopyOnWriteArrayList<>();

    private static final class QueuedProtocol {
        @NonNull
        private final BfFrame frame;
        @Nullable
        private List<RecordControl.Callback> callbacks;

        private QueuedProtocol(@NonNull BfFrame frame, @Nullable RecordControl.Callback callback) {
            this.frame = frame;
            if (callback != null) {
                this.callbacks = new ArrayList<>(1);
                this.callbacks.add(callback);
            }
        }

        @NonNull
        BfFrame frame() {
            return frame;
        }

        void addCallback(@Nullable RecordControl.Callback callback) {
            if (callback == null) {
                return;
            }
            if (callbacks == null) {
                callbacks = new ArrayList<>(2);
            }
            callbacks.add(callback);
        }

        @NonNull
        List<RecordControl.Callback> snapshotCallbacks() {
            return callbacks == null ? List.of() : new ArrayList<>(callbacks);
        }
    }

    private final BfMediaDemuxer sharedNotifyDemuxer = new BfMediaDemuxer();
    /** BES 服务的 04000400 音视频流专用 demuxer（与 02000200 控制流互不串流）。 */
    private final BfMediaDemuxer protocolMediaDemuxer = new BfMediaDemuxer();
    private final Object protocolLock = new Object();
    private final ArrayDeque<QueuedProtocol> protocolQueue = new ArrayDeque<>();
    private final ArrayDeque<BfFrame> noReplyOutbox = new ArrayDeque<>();
    private boolean protocolInFlight;
    @Nullable
    private QueuedProtocol protocolInFlightItem;
    @Nullable
    private Runnable protocolTimeoutRunnable;
    private int protocolSid = 1;
    private int mediaFrameLogCount;
    /** 显式媒体采集状态机（彻底取代旧版混杂布尔标志）。 */
    private enum MediaCaptureMode {
        IDLE,
        AI_STREAM_ONLY,
        DEBUG_FILE_RECORD,
        DRAINING
    }

    private MediaCaptureMode captureMode = MediaCaptureMode.IDLE;
    private int captureGeneration;
    /** AI_STREAM_ONLY 正在短静默收尾期间仍允许将最后解码的 PCM 尾帧投递给 AI 上行监听器。 */
    private volatile boolean aiStreamDraining;
    @NonNull
    private volatile RecordDeviceInfo deviceInfo = RecordDeviceInfo.empty();
    @NonNull
    private volatile RecordAvParams avParams = RecordAvParams.empty();
    @NonNull
    private volatile RecordAvStatus avStatus = RecordAvStatus.empty();
    @NonNull
    private volatile RecordWifiStatus wifiStatus = RecordWifiStatus.empty();
    @NonNull
    private volatile RecordDeviceRecordStatus recordStatus = new RecordDeviceRecordStatus(0, 0L, "");
    @NonNull
    private volatile RecordAiSessionState aiSessionState = RecordAiSessionState.empty();
    @Nullable
    private volatile Boolean lastKnownPhoneOnline;
    @Nullable
    private volatile Boolean lastSentPhoneOnline;
    private volatile boolean bondCompleted;
    private volatile boolean manualAiSessionOpenReply;
    private volatile boolean avStreamRequestedByHost;
    private volatile boolean debugFileCaptureEnabled;
    /** AVStart 启动过渡窗口：用于屏蔽固件在 EV_AV_START 完成前对并发 CmdAVStatus GET 误回的瞬态 status=0。 */
    private static final long AV_START_PENDING_GUARD_MS = 2_000L;
    private volatile long avStartPendingElapsedMs;
    private volatile int avStartSid;

    private record PendingAiOpenReq(int sid, int ver, int bizVer, int sessionId, int avType) {
    }

    @Nullable
    private volatile PendingAiOpenReq pendingAiOpenReq;
    @Nullable
    private volatile AiAudioStreamListener aiAudioStreamListener;
    @Nullable
    private volatile AiImageStreamListener aiImageStreamListener;
    private final CameraImageCoordinator cameraCoordinator = new CameraImageCoordinator();
    /** 摄像头画面复用最大允许帧龄下界/默认值/上界（对齐 get_camera_image 契约）。 */
    private static final long MIN_CAMERA_IMAGE_MAX_AGE_MS = 500L;
    private static final long DEFAULT_CAMERA_IMAGE_MAX_AGE_MS = 3_000L;
    private static final long MAX_CAMERA_IMAGE_MAX_AGE_MS = 10_000L;
    /** AV 视频流已运行但尚无新鲜帧时的等待上限（覆盖 5s/帧周期 + BLE 传图）。 */
    private static final long WARM_PHOTO_WAIT_TIMEOUT_MS = 9_000L;
    /** IDLE 态自治短开 AV 抓首帧的等待上限（覆盖 CmdAVStart + 3s ISP 预热 + BLE 传图）。 */
    private static final long COLD_PHOTO_WAIT_TIMEOUT_MS = 9_500L;
    private final Runnable photoTimeoutTask = this::onPhotoWaitTimeout;
    private final Runnable transientPhotoStopTimeoutTask = this::onTransientPhotoStopTimeout;
    private final ConcurrentLinkedQueue<String> pendingDeleteNames =
            new ConcurrentLinkedQueue<>();

    /** 设备 http server 端口（参考设备实现 http://ip:8080/api/file/download）。 */
    private static final int MEDIA_DOWNLOAD_PORT = 8080;
    private final MediaDownloadManager mediaDownloadManager =
            new MediaDownloadManager(new HttpUrlConnectionFetcher(), msg -> RecordLog.i(TAG, msg));
    /** 下载完成的 .opus → .pcm（与音视频页同一套 Opus 解码）。 */
    private final OggOpusToPcmConverter opusToPcm;
    private final Object downloadLock = new Object();
    @Nullable
    private volatile RecordMediaDownloadObserver mediaDownloadObserver;
    @Nullable
    private File pendingDownloadDir;
    private boolean mediaDownloadArmed;
    @Nullable
    private Surface videoSurface;
    private int videoSurfaceWidth;
    private int videoSurfaceHeight;
    @NonNull
    private RecordVideoCodec videoCodec = RecordVideoCodec.H265;
    @NonNull
    private RecordAudioCodec audioCodec = RecordAudioCodec.PCM;
    private int sampleRateHz = 16_000;
    private int channelCount = 1;
    private boolean muted;
    @NonNull
    private volatile RecordConnectionState state = RecordConnectionState.IDLE;
    @Nullable
    private volatile RecordControl.Failure lastControlFailure;
    /** 录音文件命名用的设备标识（型号/广播名）；连接时写入，空则命名回落 UNKNOWN。 */
    @NonNull
    private volatile String deviceCode = "";

    private long lastVideoBytes;
    private long lastAudioBytes;
    private long lastDecodedFrames;

    private final Runnable statsTicker = new Runnable() {
        @Override
        public void run() {
            if (state != RecordConnectionState.READY || rtspMode) {
                return;
            }
            long video = link.videoRxBytes();
            long audio = link.audioRxBytes();
            long frames = videoDecoder.decodedFrames.get();
            double videoKbps = (video - lastVideoBytes) * 8.0 / 1000.0;
            double audioKbps = (audio - lastAudioBytes) * 8.0 / 1000.0;
            double fps = frames - lastDecodedFrames;
            lastVideoBytes = video;
            lastAudioBytes = audio;
            lastDecodedFrames = frames;
            RecordLinkStats stats = new RecordLinkStats(
                    videoKbps,
                    audioKbps,
                    fps,
                    videoDecoder.queuedBytes() / 1024,
                    audioDecoder.queuedBytes() / 1024,
                    videoDecoder.droppedChunks.get(),
                    audioDecoder.droppedChunks.get());
            for (RecordSessionObserver observer : sessionObservers) {
                observer.onLinkStats(stats);
            }
            mainHandler.postDelayed(this, STATS_INTERVAL_MS);
        }
    };

    public YoRecordClientImpl(@NonNull Context context,
                               @NonNull YoBleRecordLink link,
                               @NonNull AudioCodecProviderPort codecs) {
        Context app = context.getApplicationContext();
        this.appContext = app != null ? app : context;
        this.link = Objects.requireNonNull(link, "link");
        this.opusToPcm = new OggOpusToPcmConverter(Objects.requireNonNull(codecs, "codecs"));
        this.pendantMedia = new PendantMediaRecorder(
                Objects.requireNonNull(codecs, "codecs"),
                RecordVariantBindings.createMediaDebugSink(this.appContext));
        this.pendantMedia.setOpusStatsListener((opusBytes, frames, dropped, seqMissing, finished) ->
                mainHandler.post(() -> {
                    for (RecordSessionObserver session : sessionObservers) {
                        session.onPendantOpusStats(opusBytes, frames, dropped, seqMissing, finished);
                    }
                }));
        this.pendantMedia.setMediaSavedListener((absolutePath, timestampMs, bytes, crcOk) ->
                mainHandler.post(() -> {
                    for (RecordSessionObserver session : sessionObservers) {
                        session.onPendantJpegSaved(absolutePath);
                    }
                }));
        this.pendantMedia.setPcmFrameListener((pcm16Mono, sampleRateHz) -> {
            if (cameraCoordinator.isTransientSuppressingStream()) {
                return;
            }
            if (!aiSessionState.isInSession() && !isAvStreamActive() && !aiStreamDraining) {
                return;
            }
            AiAudioStreamListener listener = aiAudioStreamListener;
            if (listener != null) {
                listener.onPcm16(pcm16Mono, sampleRateHz);
            }
        });
        // 轨道 A（按需拍照）：在 PendantMediaRecorder 非丢帧路径上直接结算 CameraImageCoordinator，
        // 彻底隔离于轨道 B 持续流的有界丢最旧队列（mediaTapImageExecutor）。
        this.pendantMedia.setOnDemandJpegListener((jpegBytes, timestampMs, crcOk, frameSeq) -> {
            if (!crcOk || jpegBytes.length == 0) {
                RecordLog.w(TAG, "Photo JPEG ignored crcOk=" + crcOk + " bytes=" + jpegBytes.length);
                return true;
            }
            long nowWallMs = System.currentTimeMillis();
            CameraImageCoordinator.FrameArrivalResult arrival;
            synchronized (protocolLock) {
                boolean hostStreamActive = isHostStreamActiveLocked();
                arrival = cameraCoordinator.onValidJpegArrived(frameSeq, hostStreamActive);
            }
            reschedulePhotoTimeout(arrival.nextTimeoutDelayMs());
            if (arrival.stopTransientAv()) {
                mainHandler.post(YoRecordClientImpl.this::finishTransientPhotoAvCapture);
            }
            if (!arrival.delivered().isEmpty()) {
                long capturedAt = timestampMs > 0L ? timestampMs : nowWallMs;
                RecordLog.i(TAG, "acquireCameraImage: received JPEG frame seq=" + arrival.frameSeq()
                        + " bytes=" + jpegBytes.length
                        + " ts=" + capturedAt
                        + " waiters=" + arrival.delivered().size()
                        + " stopTransient=" + arrival.stopTransientAv());
                for (CameraImageCallback waiter : arrival.delivered()) {
                    byte[] copy = jpegBytes.clone();
                    mainHandler.post(() -> waiter.onImage(
                            copy, capturedAt, 0L, CameraImageSource.ON_DEMAND_CAPTURE));
                }
            }
            return arrival.suppressStreamTap();
        });
        // 轨道 B（持续环境视觉流）：运行于 mediaTapImageExecutor，仅向外部持续流订阅者推送非瞬时帧。
        this.pendantMedia.setJpegFrameListener(new PendantMediaRecorder.JpegFrameListener() {
            @Override
            public void onJpegFrame(@NonNull byte[] jpegBytes, long timestampMs, boolean crcOk) {
                onJpegFrame(jpegBytes, timestampMs, crcOk, pendantMedia.latestJpegSeq());
            }

            @Override
            public void onJpegFrame(@NonNull byte[] jpegBytes, long timestampMs, boolean crcOk, long frameSeq) {
                if (!crcOk || jpegBytes.length == 0) {
                    return;
                }
                AiImageStreamListener imageListener = aiImageStreamListener;
                if (imageListener != null) {
                    imageListener.onJpeg(jpegBytes.clone(), timestampMs);
                }
            }
        });
        this.rtspPreview = new RtspPreview(this.appContext);
        rtspPreview.setListener(new RtspPreview.Listener() {
            @Override
            public void onError(@NonNull String message) {
                notifySessionError(message);
            }

            @Override
            public void onPlaying() {
                for (RecordSessionObserver session : sessionObservers) {
                    mainHandler.post(session::onRtspPlaying);
                }
            }
        });
        videoDecoder.setListener(new VideoStreamDecoder.Listener() {
            @Override
            public void onDecoderError(@NonNull String message) {
                notifySessionError(message);
            }

            @Override
            public void onVideoSizeChanged(int width, int height) {
            }
        });
        audioDecoder.setListener(new AudioStreamDecoder.Listener() {
            @Override
            public void onAudioSamples(@NonNull float[] samples) {
            }

            @Override
            public void onAudioError(@NonNull String message) {
                notifySessionError(message);
            }
        });
        avRecorder.setListener(new AvRecorder.Listener() {
            @Override
            public void onStarted(@NonNull File file) {
                String path = file.getAbsolutePath();
                mainHandler.post(() -> {
                    for (RecordSessionObserver session : sessionObservers) {
                        session.onRecordingStarted(path);
                    }
                });
            }

            @Override
            public void onFinished(@NonNull File file, long bytes, long durationMs) {
                String path = file.getAbsolutePath();
                mainHandler.post(() -> {
                    for (RecordSessionObserver session : sessionObservers) {
                        session.onRecordingFinished(path, bytes, durationMs);
                    }
                });
            }

            @Override
            public void onFailed(@NonNull String message) {
                mainHandler.post(() -> {
                    for (RecordSessionObserver session : sessionObservers) {
                        session.onRecordingFailed(message);
                    }
                });
            }
        });
        this.link.setListener(new YoBleRecordLink.Listener() {
            @Override
            public void onConnected() {
                if (state != RecordConnectionState.READY) {
                    setState(RecordConnectionState.CONNECTED);
                }
            }

            @Override
            public void onReady() {
                if (link.isProtocolLink()) {
                    // 先完成会话清空并排队传输层握手（version + bond），再发布 READY，
                    // 避免上层收到 READY 后立即调用 fetchDeviceInfo 时被 resetProtocolSession 误清。
                    startProtocolHandshake();
                    setState(RecordConnectionState.READY);
                    // READY 之后（订阅/初始化都已完成）自动协商一次 MTU；连接初始化阶段已 requestMtu(null) 关闭。
                    link.requestMtu(READY_AUTO_MTU);
                    return;
                }
                setState(RecordConnectionState.READY);
                // READY 之后（订阅/初始化都已完成）自动协商一次 MTU；连接初始化阶段已 requestMtu(null) 关闭。
                link.requestMtu(READY_AUTO_MTU);
                startPipelinesLocked();
                lastVideoBytes = link.videoRxBytes();
                lastAudioBytes = link.audioRxBytes();
                lastDecodedFrames = videoDecoder.decodedFrames.get();
                mainHandler.removeCallbacks(statsTicker);
                mainHandler.post(statsTicker);
            }

            @Override
            public void onDisconnected() {
                cleanupActiveSession();
                if (state != RecordConnectionState.DISCONNECTED) {
                    setState(RecordConnectionState.DISCONNECTED);
                }
            }

            @Override
            public void onFailed(@NonNull String message) {
                cleanupActiveSession();
                // 静默回收链路，禁止重入 onDisconnected() 造成二次清理并吞掉 DEVICE_ERROR 失败原因。
                link.disconnectQuietly();
                setState(RecordConnectionState.DISCONNECTED, RecordControl.Failure.DEVICE_ERROR);
                for (RecordConnectionObserver observer : connectionObservers) {
                    mainHandler.post(() -> observer.onConnectionFailed(message));
                }
                notifySessionError(message);
            }

            @Override
            public void onVideoBytes(@NonNull byte[] payload) {
                if (rtspMode) {
                    return;
                }
                videoDecoder.enqueue(payload);
                if (avRecorder.isRecording()) {
                    avRecorder.feedVideo(payload);
                }
            }

            @Override
            public void onAudioBytes(@NonNull byte[] payload) {
                if (rtspMode) {
                    return;
                }
                audioDecoder.enqueue(payload);
                if (avRecorder.isRecording()) {
                    avRecorder.feedAudio(payload);
                }
            }

            @Override
            public void onControlText(@NonNull String text) {
                String url = RtspControlParser.parseUrl(text);
                if (url == null) {
                    return;
                }
                enterRtspMode(url);
            }

            @Override
            public void onProtocolBytes(@NonNull byte[] payload) {
                handleProtocolBytes(payload);
            }

            @Override
            public void onProtocolMediaBytes(@NonNull byte[] payload) {
                handleProtocolMediaBytes(payload);
            }
        });
    }

    @Override
    public void connect(@NonNull String macAddress, @Nullable String deviceCode) {
        Objects.requireNonNull(macAddress, "macAddress");
        this.deviceCode = deviceCode == null ? "" : deviceCode;
        setState(RecordConnectionState.CONNECTING);
        link.connect(macAddress);
    }

    @Override
    public void disconnect() {
        cleanupActiveSession();
        // 静默断链，避免 link.disconnect() 同步重入 onDisconnected() 重复清理。
        link.disconnectQuietly();
        if (state != RecordConnectionState.DISCONNECTED) {
            setState(RecordConnectionState.DISCONNECTED);
        }
    }

    @Override
    public void close() {
        link.setListener(null);
        mainHandler.removeCallbacks(photoTimeoutTask);
        mainHandler.removeCallbacks(transientPhotoStopTimeoutTask);
        cleanupActiveSession();
        connectionObserver = null;
        connectionObservers.clear();
        sessionObserver = null;
        sessionObservers.clear();
        controlListeners.clear();
        controlEventListeners.clear();
        aiAudioStreamListener = null;
        aiImageStreamListener = null;
        pendantMedia.clearLatestJpegFrame();
        mediaDownloadObserver = null;
        mediaDownloadManager.cancel();
        pendantMedia.release();
        synchronized (pipelineLock) {
            videoSurface = null;
        }
        link.close();
        state = RecordConnectionState.IDLE;
    }

    private void cleanupActiveSession() {
        mainHandler.removeCallbacks(statsTicker);
        resetProtocolSession();
        stopRecordingQuietly();
        stopRtspPreview();
        stopPipelines();
        stopPendantCaptureNow();
    }

    @NonNull
    @Override
    public RecordControl.State connection() {
        return toControlState(state);
    }

    @NonNull
    @Override
    public RecordDevice.Snapshot snapshot() {
        RecordControl.State current = toControlState(state);
        if (current != RecordControl.State.READY) {
            return RecordDevice.Snapshot.empty(current);
        }
        return new RecordDevice.Snapshot(current, deviceInfo, avStatus, wifiStatus, recordStatus);
    }

    @Override
    public void watch(@NonNull RecordControl.Listener listener) {
        Objects.requireNonNull(listener, "listener");
        controlListeners.addIfAbsent(listener);
        RecordControl.State current = connection();
        RecordControl.Failure failure = lastControlFailure;
        RecordDevice.Snapshot snap = snapshot();
        mainHandler.post(() -> {
            if (!controlListeners.contains(listener)) {
                return;
            }
            dispatchSafe(() -> listener.onConnectionChanged(current, failure));
            dispatchSafe(() -> listener.onSnapshotChanged(snap));
        });
    }

    @Override
    public void unwatch(@NonNull RecordControl.Listener listener) {
        Objects.requireNonNull(listener, "listener");
        controlListeners.remove(listener);
    }

    @Override
    public void watchEvents(@NonNull RecordControl.EventListener listener) {
        Objects.requireNonNull(listener, "listener");
        controlEventListeners.addIfAbsent(listener);
    }

    @Override
    public void unwatchEvents(@NonNull RecordControl.EventListener listener) {
        Objects.requireNonNull(listener, "listener");
        controlEventListeners.remove(listener);
    }

    @Override
    public void fetchDeviceInfo(@NonNull RecordControl.Callback callback) {
        Objects.requireNonNull(callback, "callback");
        if (!isReady() || !link.isProtocolLink()) {
            notifyCallback(callback, new RecordControl.Outcome.Err<>(RecordControl.Failure.NOT_READY));
            return;
        }
        // 核心基础信息（info + battery）决定成败；其余探测项尽力拉取，单条不支持不拖垮整次同步。
        enqueueProtocolBatch(List.of(
                DevCommandCodec.info(),
                DevCommandCodec.battery()), callback);
        enqueueProtocol(DevCommandCodec.chargerGet());
        enqueueProtocol(DevCommandCodec.touchDetectionGet());
        enqueueProtocol(DevCommandCodec.hallDetectionGet());
        enqueueProtocol(DevCommandCodec.storageGet());
        enqueueProtocol(DevCommandCodec.deviceIdGet());
        enqueueProtocol(DevCommandCodec.temperatureGet());
    }

    @Override
    public void fetchRecordStatus(@NonNull RecordControl.Callback callback) {
        Objects.requireNonNull(callback, "callback");
        if (!isReady() || !link.isProtocolLink()) {
            notifyCallback(callback, new RecordControl.Outcome.Err<>(RecordControl.Failure.NOT_READY));
            return;
        }
        enqueueProtocol(CustomCommandCodec.recordStatus(), callback);
    }

    @Override
    public void fetchAvStatus(@NonNull RecordControl.Callback callback) {
        Objects.requireNonNull(callback, "callback");
        if (!isReady() || !link.isProtocolLink()) {
            notifyCallback(callback, new RecordControl.Outcome.Err<>(RecordControl.Failure.NOT_READY));
            return;
        }
        enqueueProtocol(CameraCommandCodec.avStatus(), callback);
    }

    @Override
    public void fetchWifiStatus(@NonNull RecordControl.Callback callback) {
        Objects.requireNonNull(callback, "callback");
        if (!isReady() || !link.isProtocolLink()) {
            notifyCallback(callback, new RecordControl.Outcome.Err<>(RecordControl.Failure.NOT_READY));
            return;
        }
        enqueueProtocol(WifiCommandCodec.status(), callback);
    }

    @Override
    public void write(@NonNull RecordDevice.Capability capability,
                      @NonNull RecordControl.Value value,
                      @NonNull RecordControl.Callback callback) {
        Objects.requireNonNull(capability, "capability");
        Objects.requireNonNull(value, "value");
        Objects.requireNonNull(callback, "callback");
        if (!isReady() || !link.isProtocolLink()) {
            notifyCallback(callback, new RecordControl.Outcome.Err<>(RecordControl.Failure.NOT_READY));
            return;
        }
        if (capability == RecordDevice.Capability.HALL_DETECTION
                && value instanceof RecordControl.Value.Toggle toggle) {
            enqueueProtocol(DevCommandCodec.hallDetectionSet(toggle.enabled() ? 1 : 0), callback);
            return;
        }
        if (capability == RecordDevice.Capability.TOUCH_DETECTION
                && value instanceof RecordControl.Value.Toggle toggle) {
            enqueueProtocol(DevCommandCodec.touchDetectionSet(toggle.enabled() ? 1 : 0), callback);
            return;
        }
        notifyCallback(callback, new RecordControl.Outcome.Err<>(RecordControl.Failure.UNSUPPORTED_CAPABILITY));
    }

    @Override
    public void perform(@NonNull RecordControl.Action action, @NonNull RecordControl.Callback callback) {
        Objects.requireNonNull(action, "action");
        Objects.requireNonNull(callback, "callback");
        if (!isReady() || !link.isProtocolLink()) {
            notifyCallback(callback, new RecordControl.Outcome.Err<>(RecordControl.Failure.NOT_READY));
            return;
        }
        if (action instanceof RecordControl.Action.FactoryReset) {
            enqueueProtocol(DevCommandCodec.factoryReset(), callback);
        } else if (action instanceof RecordControl.Action.Rename rename) {
            String trimmed = rename.name().trim();
            if (trimmed.isEmpty()) {
                notifyCallback(callback, new RecordControl.Outcome.Err<>(RecordControl.Failure.REJECTED));
                return;
            }
            enqueueProtocol(DevCommandCodec.bluetoothNameSet(trimmed), callback);
        } else if (action instanceof RecordControl.Action.SyncDeviceState) {
            fetchDeviceInfo(callback);
        } else if (action instanceof RecordControl.Action.StartRecord) {
            enqueueProtocol(CustomCommandCodec.recordStart(), callback);
        } else if (action instanceof RecordControl.Action.StopRecord) {
            enqueueProtocol(CustomCommandCodec.recordStop(), callback);
        } else {
            notifyCallback(callback, new RecordControl.Outcome.Err<>(RecordControl.Failure.UNSUPPORTED_CAPABILITY));
        }
    }

    @Override
    public boolean isReady() {
        return state == RecordConnectionState.READY;
    }

    @Override
    public void setConnectionObserver(@Nullable RecordConnectionObserver observer) {
        RecordConnectionObserver previous = this.connectionObserver;
        if (previous != null) {
            connectionObservers.remove(previous);
        }
        this.connectionObserver = observer;
        if (observer != null) {
            connectionObservers.addIfAbsent(observer);
        }
    }

    @Override
    public void addConnectionObserver(@NonNull RecordConnectionObserver observer) {
        connectionObservers.addIfAbsent(Objects.requireNonNull(observer, "observer"));
    }

    @Override
    public void removeConnectionObserver(@NonNull RecordConnectionObserver observer) {
        Objects.requireNonNull(observer, "observer");
        if (observer == connectionObserver) {
            connectionObserver = null;
        }
        connectionObservers.remove(observer);
    }

    @Override
    public void setSessionObserver(@Nullable RecordSessionObserver observer) {
        RecordSessionObserver previous = this.sessionObserver;
        if (previous != null) {
            sessionObservers.remove(previous);
        }
        this.sessionObserver = observer;
        if (observer != null) {
            sessionObservers.addIfAbsent(observer);
        }
    }

    public void addSessionObserver(@NonNull RecordSessionObserver observer) {
        sessionObservers.addIfAbsent(Objects.requireNonNull(observer, "observer"));
    }

    public void removeSessionObserver(@NonNull RecordSessionObserver observer) {
        Objects.requireNonNull(observer, "observer");
        if (observer == sessionObserver) {
            sessionObserver = null;
        }
        sessionObservers.remove(observer);
    }

    @NonNull
    @Override
    public RecordDeviceInfo deviceInfo() {
        return deviceInfo;
    }

    @Override
    public void refreshDeviceInfo() {
        if (!isReady() || !link.isProtocolLink()) {
            return;
        }
        enqueueProtocol(DevCommandCodec.info());
        enqueueProtocol(DevCommandCodec.battery());
        enqueueProtocol(DevCommandCodec.chargerGet());
        enqueueProtocol(DevCommandCodec.touchDetectionGet());
        enqueueProtocol(DevCommandCodec.hallDetectionGet());
        enqueueProtocol(DevCommandCodec.storageGet());
        enqueueProtocol(DevCommandCodec.deviceIdGet());
        enqueueProtocol(DevCommandCodec.temperatureGet());
    }

    @Override
    public void setHallDetection(boolean enabled) {
        if (!isReady() || !link.isProtocolLink()) {
            return;
        }
        enqueueProtocol(DevCommandCodec.hallDetectionSet(enabled ? 1 : 0));
    }

    @Override
    public void setTouchDetection(boolean enabled) {
        if (!isReady() || !link.isProtocolLink()) {
            return;
        }
        enqueueProtocol(DevCommandCodec.touchDetectionSet(enabled ? 1 : 0));
    }

    @Override
    public void setBluetoothName(@NonNull String name) {
        Objects.requireNonNull(name, "name");
        if (!isReady() || !link.isProtocolLink() || name.trim().isEmpty()) {
            return;
        }
        enqueueProtocol(DevCommandCodec.bluetoothNameSet(name.trim()));
    }

    @Override
    public void factoryReset() {
        if (!isReady() || !link.isProtocolLink()) {
            return;
        }
        enqueueProtocol(DevCommandCodec.factoryReset());
    }

    @NonNull
    @Override
    public RecordAvParams avParams() {
        return avParams;
    }

    @NonNull
    @Override
    public RecordAvStatus avStatus() {
        return avStatus;
    }

    @Override
    public boolean isContinuousAvStreamActive() {
        return avStatus.isActive() && !cameraCoordinator.isTransientSuppressingStream();
    }

    @NonNull
    CameraImageCoordinator cameraCoordinatorForTest() {
        return cameraCoordinator;
    }

    void setAvStatusForTest(@NonNull RecordAvStatus status) {
        this.avStatus = Objects.requireNonNull(status, "status");
    }

    void releaseMediaForTest() {
        mainHandler.removeCallbacks(photoTimeoutTask);
        mainHandler.removeCallbacks(transientPhotoStopTimeoutTask);
        pendantMedia.release();
    }

    @Override
    public void refreshAvParams() {
        if (!isReady() || !link.isProtocolLink()) {
            return;
        }
        enqueueProtocol(CameraCommandCodec.avParamsGet());
    }

    @Override
    public void setAvParams(int audioRateKbps, double videoFps) {
        if (!isReady() || !link.isProtocolLink()) {
            return;
        }
        enqueueProtocol(CameraCommandCodec.avParamsSet(audioRateKbps, videoFps));
    }

    @Override
    public void startAvStream() {
        if (!isReady() || !link.isProtocolLink()) {
            return;
        }
        CameraImageCoordinator.HostHandoffResult handoff;
        synchronized (protocolLock) {
            handoff = cameraCoordinator.handoffTransientToHostStream(() -> {
            });
            avStartPendingElapsedMs = SystemClock.elapsedRealtime();
        }
        if (handoff.cancelStopTimeout()) {
            mainHandler.removeCallbacks(transientPhotoStopTimeoutTask);
        }
        // 默认纯内存流式接收，绝不无条件落盘至公共存储；仅在 debug 构建且显式开启调试落盘时附加被动落盘旁路。
        if (RecordVariantBindings.isDebugFeaturesEnabled() && debugFileCaptureEnabled) {
            startPendantCapture();
        } else {
            startPendantStreamOnlyIfIdle();
        }
        enqueueProtocol(CameraCommandCodec.avStart());
    }

    @Override
    public void stopAvStream() {
        if (!isReady() || !link.isProtocolLink()) {
            return;
        }
        avStartPendingElapsedMs = 0L;
        avStartSid = 0;
        enqueueProtocol(CameraCommandCodec.stop());
        // 设备处理 CmdStop 前后仍可能再推几帧；收尾在 recorder 同队列，避免少 1 包。
        scheduleAvStopDrain("AVStop");
    }

    @Override
    public void refreshAvStatus() {
        if (!isReady() || !link.isProtocolLink()) {
            return;
        }
        enqueueProtocol(CameraCommandCodec.avStatus());
    }

    @Override
    public void startLive() {
        if (!isReady() || !link.isProtocolLink()) {
            return;
        }
        RecordLog.i(TAG, "startLive: 下发 Camera CmdLive(4)");
        enqueueProtocol(CameraCommandCodec.live());
    }

    @Override
    public void stopLive() {
        if (!isReady() || !link.isProtocolLink()) {
            return;
        }
        RecordLog.i(TAG, "stopLive: 下发 Camera CmdStop(6)");
        enqueueProtocol(CameraCommandCodec.stop());
    }

    @Override
    public void refreshLiveStatus() {
        if (!isReady() || !link.isProtocolLink()) {
            return;
        }
        enqueueProtocol(CameraCommandCodec.liveStatus());
    }

    @NonNull
    @Override
    public RecordWifiStatus wifiStatus() {
        return wifiStatus;
    }

    @Override
    public void wifiStaStart(@NonNull String ssid, @Nullable String password) {
        Objects.requireNonNull(ssid, "ssid");
        if (!isReady() || !link.isProtocolLink()) {
            return;
        }
        enqueueProtocol(WifiCommandCodec.startSta(ssid, password));
    }

    @Override
    public void refreshWifiStatus() {
        if (!isReady() || !link.isProtocolLink()) {
            return;
        }
        enqueueProtocol(WifiCommandCodec.status());
    }

    @Override
    public void wifiStaStop() {
        if (!isReady() || !link.isProtocolLink()) {
            return;
        }
        RecordLog.i(TAG, "wifiStaStop: 下发 CmdStop(仅断开 WiFi)");
        enqueueProtocol(WifiCommandCodec.stopWifi());
    }

    @Override
    public void wifiHttpStop() {
        if (!isReady() || !link.isProtocolLink()) {
            return;
        }
        RecordLog.i(TAG, "wifiHttpStop: 下发 CmdHttpStop(关 http + 断 WiFi)");
        cancelMediaDownload();
        enqueueProtocol(WifiCommandCodec.httpStop());
    }

    @Override
    public void recordStart() {
        if (!isReady() || !link.isProtocolLink()) {
            return;
        }
        RecordLog.i(TAG, "recordStart: 下发 CmdRecordStart");
        enqueueProtocol(CustomCommandCodec.recordStart());
        enqueueProtocol(CustomCommandCodec.recordStatus());
    }

    @Override
    public void recordStop() {
        if (!isReady() || !link.isProtocolLink()) {
            return;
        }
        RecordLog.i(TAG, "recordStop: 下发 CmdRecordStop");
        enqueueProtocol(CustomCommandCodec.recordStop());
    }

    @Override
    public void refreshRecordStatus() {
        if (!isReady() || !link.isProtocolLink()) {
            return;
        }
        enqueueProtocol(CustomCommandCodec.recordStatus());
    }

    @Override
    public void refreshRecordCount() {
        if (!isReady() || !link.isProtocolLink()) {
            return;
        }
        enqueueProtocol(CustomCommandCodec.getAudioCount());
    }

    @Override
    public void deleteRecordFile(@NonNull String filename) {
        Objects.requireNonNull(filename, "filename");
        if (!isReady() || !link.isProtocolLink()) {
            return;
        }
        pendingDeleteNames.add(filename);
        RecordLog.i(TAG, "deleteRecordFile: 下发 CmdAudioFileDelete " + filename);
        enqueueProtocol(CustomCommandCodec.audioFileDelete(filename));
    }

    @NonNull
    @Override
    public RecordAiSessionState aiSessionState() {
        return aiSessionState;
    }

    @Override
    public void sendPhoneNetworkState(boolean online) {
        lastKnownPhoneOnline = online;
        if (!isReady() || !link.isProtocolLink() || !bondCompleted) {
            return;
        }
        if (Boolean.valueOf(online).equals(lastSentPhoneOnline)) {
            return;
        }
        lastSentPhoneOnline = online;
        RecordLog.i(TAG, "Queue AI CmdNetwork IND online=" + online);
        enqueueNoReply(AiCommandCodec.network(online));
    }

    private boolean querySystemPhoneOnline() {
        try {
            ConnectivityManager cm = (ConnectivityManager) appContext.getSystemService(Context.CONNECTIVITY_SERVICE);
            if (cm == null) {
                return true;
            }
            Network active = cm.getActiveNetwork();
            if (active == null) {
                return false;
            }
            NetworkCapabilities caps = cm.getNetworkCapabilities(active);
            return caps != null
                    && caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                    && (caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)
                    || caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR)
                    || caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET));
        } catch (RuntimeException ignored) {
            return true;
        }
    }

    @Override
    public void refreshAiSessionStatus() {
        if (!isReady() || !link.isProtocolLink()) {
            return;
        }
        RecordLog.i(TAG, "refreshAiSessionStatus: 下发 CmdAiSessionStatus GET");
        enqueueProtocol(AiCommandCodec.aiSessionStatusGet());
    }

    @Override
    public void refreshAiEnable() {
        if (!isReady() || !link.isProtocolLink()) {
            return;
        }
        RecordLog.i(TAG, "refreshAiEnable: 下发 CmdAiEnable GET");
        enqueueProtocol(AiCommandCodec.aiEnableGet());
    }

    @Override
    public void setAiEnable(boolean enabled) {
        if (!isReady() || !link.isProtocolLink()) {
            return;
        }
        RecordLog.i(TAG, "setAiEnable: 下发 CmdAiEnable SET enabled=" + enabled);
        enqueueProtocol(AiCommandCodec.aiEnableSet(enabled));
    }

    @Override
    public void endAiSession() {
        if (!isReady() || !link.isProtocolLink()) {
            return;
        }
        RecordLog.i(TAG, "endAiSession: 下发 CmdAiSessionEnd");
        enqueueProtocol(AiCommandCodec.aiSessionEnd());
        stopHostStartedAvStreamIfNeeded();
    }

    @Override
    public void startAppAiStream() {
        if (!isReady() || !link.isProtocolLink()) {
            return;
        }
        CameraImageCoordinator.HostHandoffResult handoff;
        boolean needSendAvStart = false;
        synchronized (protocolLock) {
            handoff = cameraCoordinator.handoffTransientToHostStream(() -> avStreamRequestedByHost = true);
            if (!handoff.handedOffFromTransient()) {
                if (handoff.cancelStopTimeout() || !avStatus.isActive()) {
                    avStreamRequestedByHost = true;
                    avStartPendingElapsedMs = SystemClock.elapsedRealtime();
                    needSendAvStart = true;
                } else if (captureMode != MediaCaptureMode.DEBUG_FILE_RECORD) {
                    avStreamRequestedByHost = true;
                }
            }
        }
        if (handoff.cancelStopTimeout()) {
            mainHandler.removeCallbacks(transientPhotoStopTimeoutTask);
        }
        startPendantStreamOnlyIfIdle();
        if (handoff.handedOffFromTransient()) {
            RecordLog.i(TAG, "startAppAiStream: handed off active transient photo AV stream to host");
            return;
        }
        if (needSendAvStart) {
            RecordLog.i(TAG, "startAppAiStream: AV stream idle, sending CmdAVStart");
            enqueueProtocol(CameraCommandCodec.avStart());
        }
    }

    @Override
    public void stopAppAiStream() {
        stopStreamOnlyCaptureIfIdle("HostAiStreamStop");
        stopHostStartedAvStreamIfNeeded();
    }

    private void stopHostStartedAvStreamIfNeeded() {
        boolean shouldSendStop;
        synchronized (protocolLock) {
            if (!avStreamRequestedByHost) {
                return;
            }
            avStreamRequestedByHost = false;
            shouldSendStop = isReady() && link.isProtocolLink();
        }
        if (shouldSendStop) {
            RecordLog.i(TAG, "Host stream ended: stopping host-initiated AV stream (CmdStop)");
            enqueueProtocol(CameraCommandCodec.stop());
        }
    }

    private boolean isAvStreamRequestedByHost() {
        synchronized (protocolLock) {
            return avStreamRequestedByHost;
        }
    }

    private boolean isHostStreamActiveLocked() {
        return avStreamRequestedByHost || aiSessionState.isInSession();
    }

    @Override
    public void acceptAiSessionOpen() {
        PendingAiOpenReq req;
        synchronized (protocolLock) {
            req = pendingAiOpenReq;
            pendingAiOpenReq = null;
        }
        if (req == null) {
            return;
        }
        if (!isReady() || !link.isProtocolLink()) {
            return;
        }
        completeAiSessionOpen(req, false);
    }

    /**
     * 按固件 dev 分支 pendant_proto_ai.c 语义应答 CmdAiSessionOpen（3s 超时）：
     * - av_type=1（PENDANT_AI_AV_REUSE）仅在固件已处于 STATE_RECORD_AV 时发出，直接立即回 ACK；
     * - av_type=0（PENDANT_AI_AV_NEW）在 IDLE/CHARGING/MEET_RECORD 发出，回 ACK 后固件开启独立 Q&A 音频流。
     * 绝不在 ACK 前阻塞等待 CmdAVStart，避免触发固件 3s 超时。
     */
    private void completeAiSessionOpen(@NonNull PendingAiOpenReq req, boolean notifyOpenRequested) {
        clearTransientPhotoStopping();
        RecordLog.i(TAG, "TX AI CmdAiSessionOpen ACK sid=" + req.sid()
                + " sessionId=" + req.sessionId() + " avType=" + req.avType());
        sendProtocolFrameImmediate(
                AiCommandCodec.aiSessionOpenAck(req.sid(), req.ver(), req.bizVer()), false);
        aiSessionState = aiSessionState.withSessionOpened(req.sessionId(), req.avType());
        // 并行双轨：若 AV 文件录制已在运行则原地复用同一解码器并向 Agent 旁路扇出；仅在空闲/收尾独立 Q&A 时启纯流式解码。
        if (!isAvStreamActive()) {
            startPendantStreamOnlyIfIdle();
        }
        if (notifyOpenRequested) {
            for (RecordSessionObserver session : sessionObservers) {
                mainHandler.post(() -> session.onAiSessionOpenRequested(req.sessionId(), req.avType()));
            }
            notifyControlEvent(new RecordControl.Event.AiSessionOpenRequested(
                    req.sessionId(), req.avType()));
        }
        notifyAiSessionStatus(RecordAiSessionState.STATUS_ACTIVE);
    }

    @Override
    public void rejectAiSessionOpen(int errorCode) {
        PendingAiOpenReq req;
        synchronized (protocolLock) {
            req = pendingAiOpenReq;
            pendingAiOpenReq = null;
        }
        if (req == null) {
            return;
        }
        if (!isReady() || !link.isProtocolLink()) {
            return;
        }
        RecordLog.i(TAG, "TX AI CmdAiSessionOpen NCK sid=" + req.sid()
                + " sessionId=" + req.sessionId() + " err=" + errorCode);
        sendProtocolFrameImmediate(
                AiCommandCodec.aiSessionOpenNck(req.sid(), req.ver(), req.bizVer(), errorCode),
                false);
    }

    @Override
    public void setManualAiSessionOpenReply(boolean manual) {
        this.manualAiSessionOpenReply = manual;
    }

    @Override
    public void setAiAudioStreamListener(@Nullable AiAudioStreamListener listener) {
        this.aiAudioStreamListener = listener;
        // 并行旁路订阅：绝不打断或切换正在进行的 AV 落盘录制。
        if (listener != null && aiSessionState.isInSession() && !isAvStreamActive() && !pendantMedia.isSessionActive()) {
            startPendantStreamOnlyIfIdle();
        }
    }

    @Override
    public void setAiImageStreamListener(@Nullable AiImageStreamListener listener) {
        this.aiImageStreamListener = listener;
        // 并行旁路订阅：绝不打断或切换正在进行的 AV 落盘录制。
    }

    private boolean isAvStreamActive() {
        return avStatus.isActive();
    }

    @Nullable
    @Override
    public byte[] latestAiJpegBytes() {
        PendantMediaRecorder.LatestJpegFrame frame = pendantMedia.latestJpegFrame();
        return frame != null ? frame.jpegBytes().clone() : null;
    }

    @Override
    public void acquireCameraImage(
            @NonNull CameraImageFreshness freshness,
            long maxAgeMs,
            @NonNull CameraImageCallback callback) {
        Objects.requireNonNull(freshness, "freshness");
        Objects.requireNonNull(callback, "callback");
        if (!isReady() || !link.isProtocolLink()) {
            RecordLog.w(TAG, "acquireCameraImage: device not connected");
            mainHandler.post(() -> callback.onFailure(
                    RecordPhotoFailure.NOT_CONNECTED, "Device is not connected"));
            return;
        }
        long boundedMaxAgeMs = maxAgeMs <= 0L
                ? DEFAULT_CAMERA_IMAGE_MAX_AGE_MS
                : Math.max(MIN_CAMERA_IMAGE_MAX_AGE_MS, Math.min(maxAgeMs, MAX_CAMERA_IMAGE_MAX_AGE_MS));

        RecordAvStatus currentAv = avStatus;
        boolean avActive = isAvStreamActive();
        // 1. 摄像头滑盖遮挡校验：AV 运行时以实时 avType 为准；空闲态不依赖连接期缓存的 hallStatus
        //    （固件滑盖拨动不主动推送 HallStatus IND，短开 CmdAVStart 后由固件实时读霍尔传感器并通过 AVStatus.avType 裁决）。
        if (avActive && currentAv.avType() == 1) {
            RecordLog.w(TAG, "acquireCameraImage: camera covered (av_type=1)");
            mainHandler.post(() -> callback.onFailure(
                    RecordPhotoFailure.CAMERA_COVERED,
                    "Camera cover is closed (audio-only mode)"));
            return;
        }

        // 2. PREFER_RECENT：仅当 AV 流处于活跃态且最新缓存帧在单调时钟下未超过 boundedMaxAgeMs 时，0ms 零额外 BLE 指令直接复用
        long nowElapsedMs = cameraCoordinator.nowElapsedMs();
        if (freshness == CameraImageFreshness.PREFER_RECENT) {
            PendantMediaRecorder.LatestJpegFrame cached = pendantMedia.latestJpegFrame();
            if (CameraImageCoordinator.isFreshCacheHit(avActive, cached, nowElapsedMs, boundedMaxAgeMs)) {
                long frameAgeMs = CameraImageCoordinator.computeFrameAgeMs(cached, nowElapsedMs);
                byte[] copy = cached.jpegBytes().clone();
                long capturedAt = cached.timestampMs() > 0L
                        ? cached.timestampMs()
                        : Math.max(0L, System.currentTimeMillis() - frameAgeMs);
                RecordLog.i(TAG, "acquireCameraImage: live stream cache hit bytes=" + copy.length
                        + " frameAgeMs=" + frameAgeMs + " maxAgeMs=" + boundedMaxAgeMs);
                mainHandler.post(() -> callback.onImage(
                        copy, capturedAt, frameAgeMs, CameraImageSource.LIVE_STREAM_CACHE));
                return;
            }
        }

        boolean freshCapture = freshness == CameraImageFreshness.FRESH_CAPTURE;

        // 3. AV 流已运行（预热期、缓存过期或要求 FRESH_CAPTURE）：合并进入等待队列，等待下一帧满足截断序号的有效 JPEG
        if (avActive) {
            RecordLog.i(TAG, "acquireCameraImage: AV active (freshness=" + freshness
                    + "), waiting up to " + WARM_PHOTO_WAIT_TIMEOUT_MS + "ms for next JPEG frame");
            CameraImageCoordinator.ArmResult armed = cameraCoordinator.armWaiter(
                    callback,
                    freshCapture,
                    false,
                    pendantMedia.latestJpegSeq(),
                    nowElapsedMs,
                    WARM_PHOTO_WAIT_TIMEOUT_MS);
            reschedulePhotoTimeout(armed.nextTimeoutDelayMs());
            return;
        }

        // 4. 非 AV 运行态：校验固件并发互斥条件（会议录音 / 独立 AI 音频会话）
        if (recordStatus.status() == 1) {
            RecordLog.w(TAG, "acquireCameraImage: busy in local meeting recording");
            mainHandler.post(() -> callback.onFailure(
                    RecordPhotoFailure.BUSY_MEETING_RECORD,
                    "Device is currently in local meeting recording mode"));
            return;
        }
        if (aiSessionState.isInSession()) {
            RecordLog.w(TAG, "acquireCameraImage: standalone AI audio session active");
            mainHandler.post(() -> callback.onFailure(
                    RecordPhotoFailure.BUSY_AUDIO_SESSION,
                    "Device is currently streaming standalone audio; retry after speaking finishes"));
            return;
        }

        // 5. 设备空闲态：自治短开纯内存 AV 流抓取首帧有效 JPEG 后立即停流复原（若已有自治拍照在途则直接合并等待）
        clearTransientPhotoStopping();
        CameraImageCoordinator.ArmResult armed = cameraCoordinator.armWaiter(
                callback,
                freshCapture,
                true,
                pendantMedia.latestJpegSeq(),
                nowElapsedMs,
                COLD_PHOTO_WAIT_TIMEOUT_MS);
        if (armed.cancelStopTimeout()) {
            mainHandler.removeCallbacks(transientPhotoStopTimeoutTask);
        }
        reschedulePhotoTimeout(armed.nextTimeoutDelayMs());
        if (armed.startTransientAv()) {
            RecordLog.i(TAG, "acquireCameraImage: device idle, starting transient AV stream for single JPEG frame");
            startPendantStreamOnlyIfIdle();
            avStartPendingElapsedMs = SystemClock.elapsedRealtime();
            enqueueProtocol(CameraCommandCodec.avStart());
        } else {
            RecordLog.i(TAG, "acquireCameraImage: coalesced into in-flight transient AV capture"
                    + " (waiters=" + cameraCoordinator.pendingWaiterCount() + ")");
        }
    }

    @Override
    public void captureLatestPhoto(@NonNull RecordPhotoCallback callback) {
        Objects.requireNonNull(callback, "callback");
        acquireCameraImage(
                CameraImageFreshness.PREFER_RECENT,
                DEFAULT_CAMERA_IMAGE_MAX_AGE_MS,
                new CameraImageCallback() {
                    @Override
                    public void onImage(
                            @NonNull byte[] jpegBytes,
                            long capturedAtMs,
                            long frameAgeMs,
                            @NonNull CameraImageSource source) {
                        callback.onPhoto(jpegBytes, capturedAtMs);
                    }

                    @Override
                    public void onFailure(@NonNull RecordPhotoFailure failure, @NonNull String detail) {
                        callback.onFailure(failure, detail);
                    }
                });
    }

    private void reschedulePhotoTimeout(long delayMs) {
        mainHandler.removeCallbacks(photoTimeoutTask);
        if (delayMs >= 0L) {
            mainHandler.postDelayed(photoTimeoutTask, delayMs);
        }
    }

    private void finishTransientPhotoAvCapture() {
        boolean shouldStop;
        boolean stopNow = false;
        synchronized (protocolLock) {
            boolean hostStreamActive = isHostStreamActiveLocked();
            shouldStop = cameraCoordinator.beginTransientStopIfStillIdle(hostStreamActive);
            if (shouldStop) {
                stopNow = captureMode == MediaCaptureMode.AI_STREAM_ONLY && !hostStreamActive;
            }
        }
        if (!shouldStop) {
            RecordLog.i(TAG, "captureLatestPhoto: skipping transient AV stop (host took over or new capture armed)");
            return;
        }
        mainHandler.removeCallbacks(transientPhotoStopTimeoutTask);
        mainHandler.postDelayed(transientPhotoStopTimeoutTask, TRANSIENT_PHOTO_STOP_TIMEOUT_MS);
        if (isReady() && link.isProtocolLink()) {
            RecordLog.i(TAG, "captureLatestPhoto: stopping transient AV stream (CmdStop)");
            enqueueProtocol(CameraCommandCodec.stop());
        }
        // 自治拍照不走 AI 语音收尾，立即停掉仅因拍照拉起的流式解码器，避免尾包音频进入解码链路。
        if (stopNow) {
            stopPendantCaptureNow();
        }
    }

    private void clearTransientPhotoStopping() {
        if (cameraCoordinator.clearTransientPhotoStopping()) {
            mainHandler.removeCallbacks(transientPhotoStopTimeoutTask);
        }
    }

    private void onTransientPhotoStopTimeout() {
        boolean stopCaptureNow = false;
        synchronized (protocolLock) {
            if (!cameraCoordinator.consumeTransientStopTimeout()) {
                return;
            }
            if (avStatus.status() != 0 && !avStreamRequestedByHost && !debugFileCaptureEnabled) {
                avStatus = new RecordAvStatus(0, avStatus.avType(), 0);
            }
            if (!isHostStreamActiveLocked()
                    && (captureMode == MediaCaptureMode.AI_STREAM_ONLY
                    || captureMode == MediaCaptureMode.DRAINING)) {
                stopCaptureNow = true;
            }
        }
        RecordLog.w(TAG, "captureLatestPhoto: transient AV stop timed out, converging to IDLE");
        pendantMedia.clearLatestJpegFrame();
        if (stopCaptureNow) {
            stopPendantCaptureNow();
        }
    }

    private void failPendingPhoto(
            @NonNull RecordPhotoFailure failure,
            @NonNull String detail,
            boolean stopTransientIfActive) {
        CameraImageCoordinator.FailureResult result;
        synchronized (protocolLock) {
            boolean hostStreamActive = isHostStreamActiveLocked();
            result = cameraCoordinator.failAll(stopTransientIfActive, hostStreamActive);
        }
        reschedulePhotoTimeout(result.nextTimeoutDelayMs());
        if (result.stopTransientAv()) {
            mainHandler.post(this::finishTransientPhotoAvCapture);
        }
        for (CameraImageCallback pending : result.failed()) {
            mainHandler.post(() -> pending.onFailure(failure, detail));
        }
    }

    private void onPhotoWaitTimeout() {
        RecordAvStatus currentAv = avStatus;
        boolean audioOnly = currentAv.status() == 2 && currentAv.avType() == 1;
        RecordPhotoFailure failure = audioOnly ? RecordPhotoFailure.CAMERA_COVERED : RecordPhotoFailure.TIMEOUT;
        String reason = audioOnly
                ? "Camera cover is closed (audio-only mode)"
                : "No image frame received from device within timeout";
        CameraImageCoordinator.FailureResult expired;
        synchronized (protocolLock) {
            boolean hostStreamActive = isHostStreamActiveLocked();
            expired = cameraCoordinator.expireTimedOut(hostStreamActive);
        }
        reschedulePhotoTimeout(expired.nextTimeoutDelayMs());
        if (expired.stopTransientAv()) {
            mainHandler.post(this::finishTransientPhotoAvCapture);
        }
        if (!expired.failed().isEmpty()) {
            RecordLog.w(TAG, "captureLatestPhoto: timeout avStatus=" + currentAv.status()
                    + " avType=" + currentAv.avType() + " failure=" + failure
                    + " expiredWaiters=" + expired.failed().size());
            for (CameraImageCallback pending : expired.failed()) {
                mainHandler.post(() -> pending.onFailure(failure, reason));
            }
        }
    }

    @Override
    public void requestMtu(int mtu) {
        if (!isReady()) {
            return;
        }
        RecordLog.i(TAG, "requestMtu: " + mtu);
        link.requestMtu(mtu);
    }

    @Override
    public void otaStart() {
        otaStart(0);
    }

    @Override
    public void otaStart(int mode) {
        if (!isReady() || !link.isProtocolLink()) {
            return;
        }
        RecordLog.i(TAG, "otaStart: 下发 OTA CmdStart mode=" + mode);
        enqueueProtocol(OtaCommandCodec.start(mode));
    }

    @Override
    public void otaStop() {
        if (!isReady() || !link.isProtocolLink()) {
            return;
        }
        RecordLog.i(TAG, "otaStop: 下发 OTA CmdStop(0)");
        enqueueProtocol(OtaCommandCodec.stop(0));
    }

    @Override
    public void wifiHttpStart(@NonNull String ssid, @Nullable String password) {
        Objects.requireNonNull(ssid, "ssid");
        if (!isReady() || !link.isProtocolLink()) {
            return;
        }
        RecordLog.i(TAG, "wifiHttpStart: 下发 WIFI CmdHttpStart ssid=" + ssid);
        enqueueProtocol(WifiCommandCodec.httpStartSta(ssid, password));
    }

    /** 下载成功一个文件后，通知设备删除设备端同名文件。 */
    private void deleteDeviceFileAfterDownload(@NonNull String fileName) {        if (fileName == null || fileName.isEmpty()) {
            return;
        }
        mainHandler.post(() -> {
            if (!isReady() || !link.isProtocolLink()) {
                return;
            }
            RecordLog.i(TAG, "下载完成，通知设备删除: " + fileName);
            pendingDeleteNames.add(fileName);
            enqueueProtocol(CustomCommandCodec.audioFileDelete(fileName));
        });
    }

    @Override
    public void setMediaDownloadObserver(@Nullable RecordMediaDownloadObserver observer) {
        this.mediaDownloadObserver = observer;
    }

    @Override
    public void removeMediaDownloadObserver(@NonNull RecordMediaDownloadObserver observer) {
        if (this.mediaDownloadObserver == observer) {
            this.mediaDownloadObserver = null;
        }
    }

    @Override
    public void startMediaDownload(@NonNull String ssid, @Nullable String password,
                                   @Nullable File targetDir) {
        Objects.requireNonNull(ssid, "ssid");
        if (!isReady() || !link.isProtocolLink()) {
            notifyDownloadError("设备未就绪，无法下载录音");
            return;
        }
        File dir = targetDir != null ? targetDir : defaultDownloadDir();
        synchronized (downloadLock) {
            pendingDownloadDir = dir;
            mediaDownloadArmed = true;
        }
        RecordLog.i(TAG, "startMediaDownload: 下发 CmdHttpStart(STA) ssid=" + ssid
                + " pwd=" + (password == null || password.isEmpty()
                        ? "(empty)"
                        : "***(len=" + password.length() + ")")
                + " dir=" + dir);
        enqueueProtocol(WifiCommandCodec.httpStartSta(ssid, password));
    }

    @Override
    public void cancelMediaDownload() {
        synchronized (downloadLock) {
            mediaDownloadArmed = false;
            pendingDownloadDir = null;
        }
        mediaDownloadManager.cancel();
    }

    /** 设备 WiFi 连接失败时，终止本次已发起的下载并上报错误。 */
    private void handleWifiForDownload(@NonNull RecordWifiStatus status) {
        String st = status.status() == null ? "" : status.status().trim();
        if (!"failed".equalsIgnoreCase(st) && !"fail".equalsIgnoreCase(st)
                && !"error".equalsIgnoreCase(st)) {
            return;
        }
        boolean armed;
        synchronized (downloadLock) {
            armed = mediaDownloadArmed;
            mediaDownloadArmed = false;
            pendingDownloadDir = null;
        }
        if (armed) {
            String cause = status.cause();
            notifyDownloadError("WiFi 连接失败"
                    + (cause == null || cause.isEmpty() ? "" : "（" + cause + "）"));
        }
    }

    /** 收到携带 ip 的 WifiStatus 后，触发一次录音下载。 */
    private void maybeStartMediaDownload(@NonNull RecordWifiStatus status) {        String ip = status.ip();
        if (ip == null || ip.trim().isEmpty()) {
            return;
        }
        File dir;
        synchronized (downloadLock) {
            if (!mediaDownloadArmed) {
                return;
            }
            mediaDownloadArmed = false;
            dir = pendingDownloadDir;
            pendingDownloadDir = null;
        }
        final File targetDir = dir != null ? dir : defaultDownloadDir();
        final String baseUrl = "http://" + ip.trim() + ":" + MEDIA_DOWNLOAD_PORT;
        RecordLog.i(TAG, "WiFi 就绪，开始下载录音 baseUrl=" + baseUrl + " targetDir=" + targetDir);
        mediaDownloadManager.start(baseUrl, targetDir, new MediaDownloadManager.Listener() {
            @Override
            public void onStarted() {
                postDownload(RecordMediaDownloadObserver::onDownloadStarted);
            }

            @Override
            public void onManifestLoaded(int count) {
                postDownload(o -> o.onManifestLoaded(count));
            }

            @Override
            public void onFileStarted(int index, int total, String fileName) {
                postDownload(o -> o.onFileStarted(index, total, fileName));
            }

            @Override
            public void onFileProgress(int index, int total, String fileName,
                                       long downloadedBytes, long totalBytes) {
                postDownload(o -> o.onFileProgress(index, total, fileName, downloadedBytes, totalBytes));
            }

            @Override
            public void onFileSuccess(int index, int total, String fileName, File file, long bytes) {
                // 每成功一个就转成同名 .pcm（与音视频页同一套 Opus 解码）。
                convertDownloadedOpus(file);
                postDownload(o -> o.onFileSuccess(index, total, fileName, file, bytes));
                deleteDeviceFileAfterDownload(fileName);
            }

            @Override
            public void onFileFailed(int index, int total, String fileName, String reason) {
                postDownload(o -> o.onFileFailed(index, total, fileName, reason));
            }

            @Override
            public void onFinished(int successCount, int failedCount) {
                postDownload(o -> o.onDownloadFinished(successCount, failedCount));
                autoStopWifiAfterDownload();
            }

            @Override
            public void onError(String message) {
                postDownload(o -> o.onDownloadError(message));
                autoStopWifiAfterDownload();
            }
        });
    }

    /** 下载成功的 .opus 立即转成同目录同名 .pcm；失败只记日志，不影响下载结果。 */
    private void convertDownloadedOpus(@Nullable File file) {
        if (file == null || !OggOpusToPcmConverter.isOpusName(file.getName())) {
            return;
        }
        try {
            File pcm = opusToPcm.convert(file);
            if (pcm == null) {
                RecordLog.w(TAG, "Opus 转 PCM 失败（保留原文件） " + file.getName());
            }
        } catch (RuntimeException e) {
            RecordLog.w(TAG, "Opus 转 PCM 异常 " + file.getName() + " : " + e.getMessage());
        }
    }

    /** 下载流程结束（成功或失败）后自动下发 CmdHttpStop：关闭 http server 并断开 WiFi。 */
    private void autoStopWifiAfterDownload() {
        mainHandler.post(() -> {
            if (!isReady() || !link.isProtocolLink()) {
                return;
            }
            RecordLog.i(TAG, "下载结束，自动下发 CmdHttpStop(关服务+断WiFi)");
            enqueueProtocol(WifiCommandCodec.httpStop());
        });
    }

    @FunctionalInterface
    private interface DownloadNotify {
        void apply(@NonNull RecordMediaDownloadObserver observer);
    }

    private void postDownload(@NonNull DownloadNotify notify) {
        RecordMediaDownloadObserver observer = mediaDownloadObserver;
        if (observer != null) {
            mainHandler.post(() -> notify.apply(observer));
        }
    }

    private void notifyDownloadError(@NonNull String message) {
        postDownload(o -> o.onDownloadError(message));
    }

    @NonNull
    private File defaultDownloadDir() {
        File base = appContext.getExternalFilesDir(null);
        if (base == null) {
            base = appContext.getFilesDir();
        }
        File dir = new File(base, "recordDownload");
        if (!dir.exists() && !dir.mkdirs() && !dir.isDirectory()) {
            RecordLog.w(TAG, "无法创建下载目录: " + dir);
        }
        return dir;
    }

    @Override
    public void setVideoSurface(@Nullable Surface surface) {
        setVideoSurface(surface, videoSurfaceWidth, videoSurfaceHeight);
    }

    @Override
    public void setVideoSurface(@Nullable Surface surface, int width, int height) {
        synchronized (pipelineLock) {
            videoSurface = surface;
            videoSurfaceWidth = Math.max(0, width);
            videoSurfaceHeight = Math.max(0, height);
            if (rtspMode) {
                rtspPreview.setSurface(surface, videoSurfaceWidth, videoSurfaceHeight);
            } else if (state == RecordConnectionState.READY) {
                restartVideoLocked();
            }
        }
    }

    @Override
    public void startRtspPreview(@NonNull String rtspUrl) {
        Objects.requireNonNull(rtspUrl, "rtspUrl");
        String parsed = RtspControlParser.parseUrl(rtspUrl);
        if (parsed == null) {
            notifySessionError("无效的 RTSP 地址");
            return;
        }
        enterRtspMode(parsed);
    }

    @Override
    public void setVideoCodec(@NonNull RecordVideoCodec codec) {
        stopRecordingQuietly();
        synchronized (pipelineLock) {
            this.videoCodec = Objects.requireNonNull(codec, "codec");
            if (state == RecordConnectionState.READY) {
                restartVideoLocked();
            }
        }
    }

    @Override
    public void setAudioConfig(@NonNull RecordAudioCodec codec, int sampleRateHz, int channelCount) {
        stopRecordingQuietly();
        synchronized (pipelineLock) {
            this.audioCodec = Objects.requireNonNull(codec, "codec");
            this.sampleRateHz = sampleRateHz;
            this.channelCount = channelCount;
            if (state == RecordConnectionState.READY) {
                restartAudioLocked();
            }
        }
    }

    @Override
    public void setMuted(boolean muted) {
        this.muted = muted;
        audioDecoder.setMuted(muted);
    }

    @Override
    public void sendText(@NonNull String text) {
        link.writeRxText(Objects.requireNonNull(text, "text"));
    }

    @Override
    public void sendRawBytes(@NonNull byte[] payload) {
        Objects.requireNonNull(payload, "payload");
        if (payload.length == 0 || !isReady()) {
            return;
        }
        link.writeBytes(payload);
    }

    @Override
    public void previewRtsp(@NonNull String url) {
        String parsed = RtspControlParser.parseUrl(Objects.requireNonNull(url, "url"));
        if (parsed == null) {
            notifySessionError("无效的 RTSP URL");
            return;
        }
        mainHandler.post(() -> enterRtspMode(parsed));
    }

    @Override
    public void startRecording() {
        File dir = appContext.getExternalFilesDir(null);
        if (dir == null) {
            dir = appContext.getFilesDir();
        }
        File out = new File(new File(dir, "record"),
                RecordFileName.build(deviceCode, RecordFileName.TYPE_AV,
                        System.currentTimeMillis(), "mp4"));
        startRecording(out.getAbsolutePath());
    }

    @Override
    public void startRecording(@NonNull String absolutePath) {
        Objects.requireNonNull(absolutePath, "absolutePath");
        if (absolutePath.isEmpty()) {
            notifyRecordingFailed("录制路径无效");
            return;
        }
        if (state != RecordConnectionState.READY) {
            notifyRecordingFailed("设备未就绪，无法开始录制");
            return;
        }
        if (rtspMode) {
            notifyRecordingFailed("RTSP 预览模式下暂不支持录制");
            return;
        }
        if (avRecorder.isRecording()) {
            notifyRecordingFailed("已在录制中");
            return;
        }
        RecordVideoCodec video;
        synchronized (pipelineLock) {
            video = videoCodec;
        }
        // 录制封装与预览解码配置解耦：P0 固定尝试 AAC-ADTS 进 MP4。
        avRecorder.start(new File(absolutePath), AvRecorder.Config.of(video, RecordAudioCodec.AAC));
    }

    @Override
    public void stopRecording() {
        if (!avRecorder.isRecording()) {
            return;
        }
        avRecorder.stop();
    }

    @Override
    public boolean isRecording() {
        return avRecorder.isRecording();
    }

    private void stopRecordingQuietly() {
        if (avRecorder.isRecording()) {
            avRecorder.stop();
        }
    }

    private void notifyRecordingFailed(@NonNull String message) {
        mainHandler.post(() -> {
            for (RecordSessionObserver session : sessionObservers) {
                session.onRecordingFailed(message);
            }
        });
    }

    private void startPipelinesLocked() {
        synchronized (pipelineLock) {
            restartAudioLocked();
            restartVideoLocked();
        }
    }

    /**
     * 并行双轨采集状态机：
     * - 主轨（AV 落盘）：AV 状态为 1/2 时保持 {@link #startPendantCapture()}，绝不被只读消费者打断；
     *   仅当本次流由 {@link #startAppAiStream()} 主动发起且处于 {@code AI_STREAM_ONLY} 时保持无落盘流式；
     * - 停流收尾：收到真实 {@code status=0}（Hall 合盖 / 设备按键停流 / AVStop）时按当前模式静默收尾或停流，
     *   确保旧文件关闭且下次起流不会残留旧状态；
     * - 旁轨（只读消费）：经由 {@link PendantMediaRecorder} 内部异步隔离分发器扇出 PCM / JPEG。
     */
    @Override
    public void setDebugFileCaptureEnabled(boolean enabled) {
        if (!RecordVariantBindings.isDebugFeaturesEnabled()) {
            synchronized (protocolLock) {
                this.debugFileCaptureEnabled = false;
            }
            return;
        }
        boolean stopActiveDebugSink = false;
        synchronized (protocolLock) {
            this.debugFileCaptureEnabled = enabled;
            if (!enabled && captureMode == MediaCaptureMode.DEBUG_FILE_RECORD && isAvStreamActive()) {
                captureMode = MediaCaptureMode.AI_STREAM_ONLY;
                captureGeneration++;
                aiStreamDraining = false;
                stopActiveDebugSink = true;
            }
        }
        RecordLog.i(TAG, "setDebugFileCaptureEnabled: enabled=" + enabled);
        if (stopActiveDebugSink) {
            RecordLog.stateTransition(TAG, "MediaCaptureMode",
                    "DEBUG_FILE_RECORD", "AI_STREAM_ONLY", "debug_file_capture_disabled");
            pendantMedia.stopDebugCapture();
        }
    }

    @Override
    public boolean isDebugFileCaptureEnabled() {
        return RecordVariantBindings.isDebugFeaturesEnabled() && debugFileCaptureEnabled;
    }

    private void syncPendantCaptureWithAvStatus(int status) {
        if (status == 1 || status == 2) {
            boolean keepStreamOnly;
            synchronized (protocolLock) {
                keepStreamOnly = !RecordVariantBindings.isDebugFeaturesEnabled()
                        || !debugFileCaptureEnabled
                        || ((avStreamRequestedByHost || cameraCoordinator.isTransientPhotoAvActive())
                                && captureMode == MediaCaptureMode.AI_STREAM_ONLY);
            }
            if (keepStreamOnly) {
                startPendantStreamOnlyIfIdle();
                return;
            }
            startPendantCapture();
            return;
        }
        if (status == 0) {
            MediaCaptureMode mode;
            synchronized (protocolLock) {
                avStreamRequestedByHost = false;
                mode = captureMode;
            }
            pendantMedia.clearLatestJpegFrame();
            if (mode == MediaCaptureMode.DEBUG_FILE_RECORD) {
                scheduleAvStopDrain("AVStatusStopped");
            } else if (mode == MediaCaptureMode.AI_STREAM_ONLY && !aiSessionState.isInSession()) {
                if (cameraCoordinator.isTransientSuppressingStream()) {
                    stopPendantCaptureNow();
                } else {
                    scheduleAiStreamDrain("AVStatusStopped");
                }
            }
        }
    }

    private void startPendantStreamOnlyIfIdle() {
        MediaCaptureMode previous;
        synchronized (protocolLock) {
            if (captureMode == MediaCaptureMode.AI_STREAM_ONLY
                    || captureMode == MediaCaptureMode.DEBUG_FILE_RECORD) {
                RecordLog.i(TAG, "startPendantStreamOnlyIfIdle: active captureMode=" + captureMode
                        + ", reusing parallel tap");
                return;
            }
            previous = captureMode;
            captureMode = MediaCaptureMode.AI_STREAM_ONLY;
            captureGeneration++;
            aiStreamDraining = false;
            sharedNotifyDemuxer.reset();
            protocolMediaDemuxer.reset();
            mediaFrameLogCount = 0;
        }
        RecordLog.stateTransition(TAG, "MediaCaptureMode",
                previous.name(), "AI_STREAM_ONLY", "stream_only_start");
        pendantMedia.startStreamOnly();
    }

    private void startPendantCapture() {
        if (!RecordVariantBindings.isDebugFeaturesEnabled() || !debugFileCaptureEnabled) {
            startPendantStreamOnlyIfIdle();
            return;
        }
        boolean resetDemuxers;
        MediaCaptureMode previous;
        synchronized (protocolLock) {
            if (captureMode == MediaCaptureMode.DEBUG_FILE_RECORD) {
                RecordLog.i(TAG, "startPendantCapture: already active, skip");
                return;
            }
            previous = captureMode;
            resetDemuxers = (previous == MediaCaptureMode.IDLE || previous == MediaCaptureMode.DRAINING);
            captureMode = MediaCaptureMode.DEBUG_FILE_RECORD;
            captureGeneration++;
            aiStreamDraining = false;
            if (resetDemuxers) {
                sharedNotifyDemuxer.reset();
                protocolMediaDemuxer.reset();
                mediaFrameLogCount = 0;
            }
        }
        RecordLog.stateTransition(TAG, "MediaCaptureMode", previous.name(), "DEBUG_FILE_RECORD", "debug_av_record");
        pendantMedia.startWithDebugCapture(deviceCode);
    }

    /** 仅当处于纯流式模式且无活跃 AV / AI 会话时进入短静默收尾；绝不触碰 DEBUG_FILE_RECORD 主轨。 */
    private void stopStreamOnlyCaptureIfIdle(@NonNull String reason) {
        boolean shouldStop;
        synchronized (protocolLock) {
            shouldStop = captureMode == MediaCaptureMode.AI_STREAM_ONLY
                    && !aiSessionState.isInSession()
                    && !isAvStreamActive();
        }
        if (!shouldStop) {
            return;
        }
        if (cameraCoordinator.isTransientSuppressingStream()) {
            stopPendantCaptureNow();
            return;
        }
        scheduleAiStreamDrain(reason);
    }

    /** AI 纯流式短静默收尾：冲刷 demuxer 残留末尾帧并保留短窗口解码最后语音音节。 */
    private void scheduleAiStreamDrain(@NonNull String reason) {
        MediaCaptureMode previous;
        int expectedGen;
        synchronized (protocolLock) {
            if (captureMode != MediaCaptureMode.AI_STREAM_ONLY) {
                return;
            }
            previous = captureMode;
            captureMode = MediaCaptureMode.DRAINING;
            expectedGen = ++captureGeneration;
            aiStreamDraining = !cameraCoordinator.isTransientSuppressingStream();
        }
        RecordLog.stateTransition(TAG, "MediaCaptureMode", previous.name(), "DRAINING", reason);
        RecordLog.i(TAG, "已安排 AI 流式短静默收尾 reason=" + reason
                + " quietMs=" + AI_STOP_QUIET_MS
                + " minMs=" + AI_STOP_MIN_MS
                + " maxMs=" + AI_STOP_DRAIN_MAX_MS);
        pendantMedia.stopGracefully(
                AI_STOP_QUIET_MS,
                AI_STOP_MIN_MS,
                AI_STOP_DRAIN_MAX_MS,
                this::flushDemuxersPending,
                () -> onCaptureDrainClosed(expectedGen));
    }

    private void scheduleAvStopDrain(@NonNull String reason) {
        MediaCaptureMode previous;
        int expectedGen;
        synchronized (protocolLock) {
            previous = captureMode;
            if (previous == MediaCaptureMode.IDLE) {
                return;
            }
            captureMode = MediaCaptureMode.DRAINING;
            expectedGen = ++captureGeneration;
            aiStreamDraining = false;
        }
        RecordLog.stateTransition(TAG, "MediaCaptureMode", previous.name(), "DRAINING", reason);
        RecordLog.i(TAG, "已安排 AVStop 静默收尾 reason=" + reason
                + " quietMs=" + AV_STOP_QUIET_MS
                + " minMs=" + AV_STOP_MIN_MS
                + " maxMs=" + AV_STOP_DRAIN_MAX_MS);
        pendantMedia.stopGracefully(
                AV_STOP_QUIET_MS,
                AV_STOP_MIN_MS,
                AV_STOP_DRAIN_MAX_MS,
                this::flushDemuxersPending,
                () -> onCaptureDrainClosed(expectedGen));
    }

    private void onCaptureDrainClosed(int expectedGen) {
        boolean transitioned = false;
        synchronized (protocolLock) {
            if (captureMode == MediaCaptureMode.DRAINING && captureGeneration == expectedGen) {
                captureMode = MediaCaptureMode.IDLE;
                aiStreamDraining = false;
                transitioned = true;
            }
        }
        if (transitioned) {
            RecordLog.stateTransition(TAG, "MediaCaptureMode", "DRAINING", "IDLE", "drain_complete");
        }
    }

    @NonNull
    private List<MediaFrame> flushDemuxersPending() {
        List<MediaFrame> shared;
        List<MediaFrame> media;
        synchronized (protocolLock) {
            shared = sharedNotifyDemuxer.flushPending();
            media = protocolMediaDemuxer.flushPending();
        }
        if (shared.isEmpty() && media.isEmpty()) {
            return List.of();
        }
        if (shared.isEmpty()) {
            return media;
        }
        if (media.isEmpty()) {
            return shared;
        }
        List<MediaFrame> combined = new ArrayList<>(shared.size() + media.size());
        combined.addAll(shared);
        combined.addAll(media);
        return combined;
    }

    private void stopPendantCaptureNow() {
        MediaCaptureMode previous;
        synchronized (protocolLock) {
            previous = captureMode;
            captureMode = MediaCaptureMode.IDLE;
            captureGeneration++;
            aiStreamDraining = false;
        }
        if (previous != MediaCaptureMode.IDLE) {
            RecordLog.stateTransition(TAG, "MediaCaptureMode", previous.name(), "IDLE", "stop_now");
        }
        pendantMedia.stop();
    }

    @NonNull
    private static String mediaTypeName(int type) {
        if (type == MediaFrame.TYPE_OPUS) {
            return "opus";
        }
        if (type == MediaFrame.TYPE_JPEG) {
            return "jpeg";
        }
        return "type=" + type;
    }

    @NonNull
    @Override
    public File pendantStorageDirectory() {
        File dir = RecordVariantBindings.pendantStorageDirectory(appContext);
        return dir != null ? dir : new File("");
    }

    @NonNull
    @Override
    public List<File> listPendantPcmFiles() {
        return RecordVariantBindings.listPendantPcmFiles(appContext);
    }

    @NonNull
    @Override
    public List<File> listPendantMediaFiles() {
        return RecordVariantBindings.listPendantMediaFiles(appContext);
    }

    @Override
    public int clearPendantStorage() {
        return RecordVariantBindings.clearPendantStorage(appContext);
    }

    private void stopPipelines() {
        synchronized (pipelineLock) {
            videoDecoder.stop();
            audioDecoder.stop();
        }
    }

    private void enterRtspMode(@NonNull String url) {
        Surface surface;
        int width;
        int height;
        synchronized (pipelineLock) {
            surface = videoSurface;
            width = videoSurfaceWidth;
            height = videoSurfaceHeight;
        }
        stopRecordingQuietly();
        stopPipelines();
        rtspMode = true;
        rtspUrl = url;
        rtspPreview.start(url, surface, width, height);
        notifyPreviewModeChanged(RecordPreviewMode.RTSP, url);
    }

    @Override
    public void stopRtspPreview() {
        rtspPreview.stop();
        rtspMode = false;
        rtspUrl = "";
    }
    private void notifyPreviewModeChanged(
            @NonNull RecordPreviewMode mode, @NonNull String url) {
        for (RecordSessionObserver session : sessionObservers) {
            mainHandler.post(() -> session.onPreviewModeChanged(mode, url));
        }
    }

    private void restartVideoLocked() {
        videoDecoder.stop();
        Surface surface = videoSurface;
        if (surface == null || !surface.isValid()) {
            return;
        }
        videoDecoder.start(surface, mimeFor(videoCodec));
    }

    private void restartAudioLocked() {
        audioDecoder.stop();
        audioDecoder.setMuted(muted);
        audioDecoder.start(new AudioStreamDecoder.Config(audioCodec, sampleRateHz, channelCount));
    }

    @NonNull
    private static String mimeFor(@NonNull RecordVideoCodec codec) {
        return codec == RecordVideoCodec.H264
                ? MediaFormat.MIMETYPE_VIDEO_AVC
                : MediaFormat.MIMETYPE_VIDEO_HEVC;
    }

    private void setState(@NonNull RecordConnectionState next) {
        setState(next, null);
    }

    private void setState(@NonNull RecordConnectionState next, @Nullable RecordControl.Failure failure) {
        RecordConnectionState prevState = state;
        RecordControl.State prevControl = toControlState(prevState);
        state = next;
        lastControlFailure = next == RecordConnectionState.DISCONNECTED ? failure : null;
        if (prevState != next) {
            RecordLog.stateTransition(TAG, "RecordConnectionState",
                    prevState.name(), next.name(), failure != null ? failure.name() : null);
        } else if (failure != null) {
            RecordLog.w(TAG, "RecordConnectionState failure while " + next.name() + ": " + failure.name());
        }
        for (RecordConnectionObserver observer : connectionObservers) {
            mainHandler.post(() -> observer.onConnectionStateChanged(next));
        }
        RecordControl.State controlState = toControlState(next);
        if (controlState == prevControl && failure == null) {
            return;
        }
        RecordDevice.Snapshot snap = snapshot();
        mainHandler.post(() -> {
            for (RecordControl.Listener listener : controlListeners) {
                dispatchSafe(() -> listener.onConnectionChanged(controlState, failure));
                dispatchSafe(() -> listener.onSnapshotChanged(snap));
            }
        });
        if (next == RecordConnectionState.READY) {
            drainProtocolQueue();
        }
    }

    private static void dispatchSafe(@NonNull Runnable action) {
        try {
            action.run();
        } catch (RuntimeException e) {
            RecordLog.e(TAG, "Control listener execution failed", e);
        }
    }

    @NonNull
    private static RecordControl.State toControlState(@NonNull RecordConnectionState s) {
        return switch (s) {
            case IDLE -> RecordControl.State.IDLE;
            case CONNECTING, CONNECTED -> RecordControl.State.CONNECTING;
            case READY -> RecordControl.State.READY;
            case DISCONNECTED -> RecordControl.State.DISCONNECTED;
        };
    }

    private void notifyControlEvent(@NonNull RecordControl.Event event) {
        RecordDevice.Snapshot snap = snapshot();
        mainHandler.post(() -> {
            for (RecordControl.Listener listener : controlListeners) {
                dispatchSafe(() -> listener.onDeviceEvent(event));
                dispatchSafe(() -> listener.onSnapshotChanged(snap));
            }
            for (RecordControl.EventListener listener : controlEventListeners) {
                dispatchSafe(() -> listener.onDeviceEvent(event));
            }
        });
    }

    private void notifyCallback(@Nullable RecordControl.Callback callback,
                                @NonNull RecordControl.Outcome<Void> result) {
        if (callback == null) {
            return;
        }
        mainHandler.post(() -> dispatchSafe(() -> callback.onResult(result)));
    }

    private void notifySessionError(@NonNull String message) {
        for (RecordSessionObserver session : sessionObservers) {
            mainHandler.post(() -> session.onSessionError(message));
        }
    }

    private void startProtocolHandshake() {
        resetProtocolSession();
        String androidId = Settings.Secure.getString(
                appContext.getContentResolver(), Settings.Secure.ANDROID_ID);
        String bondUuid = (androidId != null && !androidId.isEmpty())
                ? androidId
                : UUID.randomUUID().toString();
        String phoneModel = Build.MODEL != null ? Build.MODEL : "Android";
        RecordLog.i(TAG, "Starting protocol full handshake (version + bond + ai + av + record + live + touch + hall + battery + charger)");
        enqueueProtocolInternal(BaseCommandCodec.version(), null, true);
        enqueueProtocolInternal(BaseCommandCodec.bond(bondUuid, phoneModel, System.currentTimeMillis()), null, true);
        enqueueProtocolInternal(AiCommandCodec.aiSessionStatusGet(), null, true);
        enqueueProtocolInternal(AiCommandCodec.aiEnableGet(), null, true);
        enqueueProtocolInternal(CameraCommandCodec.avStatus(), null, true);
        enqueueProtocolInternal(CustomCommandCodec.recordStatus(), null, true);
        enqueueProtocolInternal(CameraCommandCodec.liveStatus(), null, true);
        enqueueProtocolInternal(DevCommandCodec.touchDetectionGet(), null, true);
        enqueueProtocolInternal(DevCommandCodec.hallDetectionGet(), null, true);
        enqueueProtocolInternal(DevCommandCodec.hallStatusGet(), null, true);
        enqueueProtocolInternal(DevCommandCodec.battery(), null, true);
        enqueueProtocolInternal(DevCommandCodec.chargerGet(), null, true);
    }

    private void resetProtocolSession() {
        mainHandler.removeCallbacks(transientPhotoStopTimeoutTask);
        Runnable timeoutToCancel;
        List<QueuedProtocol> cancelled = new ArrayList<>();
        boolean hadAiSession;
        boolean hadPendingOpen;
        synchronized (protocolLock) {
            hadAiSession = aiSessionState.isInSession()
                    || captureMode == MediaCaptureMode.AI_STREAM_ONLY
                    || aiStreamDraining;
            avStreamRequestedByHost = false;
            avStartPendingElapsedMs = 0L;
            avStartSid = 0;
            bondCompleted = false;
            lastSentPhoneOnline = null;
            timeoutToCancel = protocolTimeoutRunnable;
            protocolTimeoutRunnable = null;
            if (protocolInFlightItem != null) {
                cancelled.add(protocolInFlightItem);
            }
            cancelled.addAll(protocolQueue);
            protocolQueue.clear();
            noReplyOutbox.clear();
            protocolInFlight = false;
            protocolInFlightItem = null;
            captureMode = MediaCaptureMode.IDLE;
            captureGeneration++;
            aiStreamDraining = false;
            hadPendingOpen = pendingAiOpenReq != null;
            pendingAiOpenReq = null;
            sharedNotifyDemuxer.reset();
            protocolMediaDemuxer.reset();
            mediaFrameLogCount = 0;
        }
        if (timeoutToCancel != null) {
            mainHandler.removeCallbacks(timeoutToCancel);
        }
        deviceInfo = RecordDeviceInfo.empty();
        avParams = RecordAvParams.empty();
        avStatus = RecordAvStatus.empty();
        wifiStatus = RecordWifiStatus.empty();
        recordStatus = new RecordDeviceRecordStatus(0, 0L, "");
        aiSessionState = RecordAiSessionState.empty();
        pendantMedia.clearLatestJpegFrame();
        cameraCoordinator.clearTransientPhotoStopping();
        failPendingPhoto(RecordPhotoFailure.NOT_CONNECTED, "Device disconnected", false);
        pendingDeleteNames.clear();
        if (hadAiSession || hadPendingOpen) {
            for (RecordSessionObserver session : sessionObservers) {
                mainHandler.post(session::onAiSessionDisconnected);
            }
            notifyControlEvent(new RecordControl.Event.AiSessionDisconnected());
        }
        synchronized (downloadLock) {
            mediaDownloadArmed = false;
            pendingDownloadDir = null;
        }
        mediaDownloadManager.cancel();
        for (QueuedProtocol item : cancelled) {
            notifyCallbacks(item.snapshotCallbacks(),
                    new RecordControl.Outcome.Err<>(RecordControl.Failure.DISCONNECTED));
        }
    }

    private void enqueueProtocol(@NonNull BfFrame frame) {
        enqueueProtocol(frame, null);
    }

    private void enqueueProtocol(@NonNull BfFrame frame, @Nullable RecordControl.Callback callback) {
        enqueueProtocolInternal(frame, callback, false);
    }

    /** 仅对无参、幂等的纯查询 GET 指令做去重合并，绝不合并会改变设备状态的动作命令。 */
    private static boolean isCoalescableGet(@NonNull BfFrame frame) {
        if (frame.cmdType() != BfFlags.CMD_TYPE_REQ
                || frame.reqType() != BfFlags.REQ_TYPE_GETTER
                || frame.dataType() != BfFlags.DATA_TYPE_NONE
                || frame.data().length != 0) {
            return false;
        }
        int biz = frame.biz();
        int cmd = frame.cmd();
        if (biz == Biz.BASE.index) {
            return cmd == 0;
        }
        if (biz == Biz.DEV.index) {
            return cmd != 6; // 排除 factoryReset(6)
        }
        if (biz == Biz.WIFI.index) {
            return cmd == 0;
        }
        if (biz == Biz.CUSTOM.index) {
            return cmd == 2 || cmd == 3 || cmd == 7 || cmd == 11;
        }
        if (biz == Biz.CAMERA.index) {
            return cmd == 0 || cmd == 1 || cmd == 11 || cmd == 13 || cmd == 14;
        }
        if (biz == Biz.AI.index) {
            return cmd == 3 || cmd == 4;
        }
        return false;
    }

    private static boolean sameBizCmd(@NonNull BfFrame a, @NonNull BfFrame b) {
        return a.biz() == b.biz() && a.cmd() == b.cmd();
    }

    private void enqueueProtocolInternal(@NonNull BfFrame frame,
                                         @Nullable RecordControl.Callback callback,
                                         boolean allowPreReady) {
        boolean coalescedIntoInFlight = false;
        synchronized (protocolLock) {
            if (!allowPreReady && !isReady()) {
                notifyCallback(callback, new RecordControl.Outcome.Err<>(RecordControl.Failure.NOT_READY));
                return;
            }
            if (isCoalescableGet(frame)) {
                boolean hitMutatingBarrier = false;
                Iterator<QueuedProtocol> it = protocolQueue.descendingIterator();
                while (it.hasNext()) {
                    QueuedProtocol existing = it.next();
                    if (sameBizCmd(existing.frame(), frame)) {
                        if (isCoalescableGet(existing.frame())) {
                            existing.addCallback(callback);
                            RecordLog.d(TAG, "Coalesced queued GET "
                                    + RecordCommandTable.name(frame.biz(), frame.cmd())
                                    + " biz=" + frame.biz() + " cmd=" + frame.cmd());
                            return;
                        }
                        hitMutatingBarrier = true;
                        break;
                    }
                }
                if (!hitMutatingBarrier
                        && protocolInFlight
                        && protocolInFlightItem != null
                        && sameBizCmd(protocolInFlightItem.frame(), frame)
                        && isCoalescableGet(protocolInFlightItem.frame())) {
                    protocolInFlightItem.addCallback(callback);
                    coalescedIntoInFlight = true;
                    RecordLog.d(TAG, "Coalesced in-flight GET "
                            + RecordCommandTable.name(frame.biz(), frame.cmd())
                            + " biz=" + frame.biz() + " cmd=" + frame.cmd()
                            + " sid=" + protocolInFlightItem.frame().sid());
                }
            }
            if (!coalescedIntoInFlight) {
                int nextSid = protocolSid;
                // Strictly partition APP SIDs to 1..127 so they never collide with firmware device-initiated 0x80..0xFF.
                protocolSid = (protocolSid % 127) + 1;
                BfFrame stamped = BfFrame.build(frame.biz(), frame.cmd())
                        .ver(frame.ver())
                        .bizVer(frame.bizVer())
                        .sid(nextSid)
                        .dataType(frame.dataType())
                        .cmdType(frame.cmdType())
                        .reqType(frame.reqType())
                        .bigData(frame.bigData())
                        .data(frame.data())
                        .build();
                protocolQueue.addLast(new QueuedProtocol(stamped, callback));
            }
        }
        if (coalescedIntoInFlight) {
            if (callback != null) {
                mainHandler.post(callback::onStarted);
            }
            return;
        }
        drainProtocolQueue();
    }

    private void enqueueProtocolBatch(@NonNull List<BfFrame> frames, @NonNull RecordControl.Callback callback) {
        if (frames.isEmpty()) {
            notifyCallback(callback, new RecordControl.Outcome.Ok<>(null));
            return;
        }
        AtomicInteger remaining = new AtomicInteger(frames.size());
        AtomicReference<RecordControl.Failure> firstFailure = new AtomicReference<>();
        AtomicBoolean startedSent = new AtomicBoolean(false);
        RecordControl.Callback aggregator = new RecordControl.Callback() {
            @Override
            public void onStarted() {
                if (startedSent.compareAndSet(false, true)) {
                    mainHandler.post(callback::onStarted);
                }
            }

            @Override
            public void onResult(@NonNull RecordControl.Outcome<Void> result) {
                if (result instanceof RecordControl.Outcome.Err<Void> err) {
                    firstFailure.compareAndSet(null, err.failure());
                }
                if (remaining.decrementAndGet() == 0) {
                    RecordControl.Failure failure = firstFailure.get();
                    notifyCallback(callback, failure == null
                            ? new RecordControl.Outcome.Ok<>(null)
                            : new RecordControl.Outcome.Err<>(failure));
                }
            }
        };
        for (BfFrame frame : frames) {
            enqueueProtocol(frame, aggregator);
        }
    }

    private void enqueueNoReply(@NonNull BfFrame frame) {
        synchronized (protocolLock) {
            noReplyOutbox.addLast(frame);
        }
        drainProtocolQueue();
    }

    private void drainProtocolQueue() {
        List<BfFrame> noReplyBatch = null;
        QueuedProtocol next = null;
        Runnable timeoutTask = null;
        List<RecordControl.Callback> startedCallbacks = null;
        synchronized (protocolLock) {
            if (protocolInFlight || !isReady()) {
                return;
            }
            if (!noReplyOutbox.isEmpty()) {
                noReplyBatch = new ArrayList<>(noReplyOutbox);
                noReplyOutbox.clear();
            }
            if (!protocolQueue.isEmpty()) {
                next = protocolQueue.pollFirst();
                protocolInFlight = true;
                protocolInFlightItem = next;
                final QueuedProtocol expected = next;
                timeoutTask = () -> onProtocolTimeout(expected);
                protocolTimeoutRunnable = timeoutTask;
                startedCallbacks = next.snapshotCallbacks();
            }
        }
        if (noReplyBatch != null) {
            for (BfFrame ind : noReplyBatch) {
                sendProtocolFrameImmediate(ind, true);
            }
        }
        if (next == null) {
            return;
        }
        final QueuedProtocol expected = next;
        BfFrame frame = next.frame();
        byte[] encoded = BfCodec.encode(frame);
        String cmdName = RecordCommandTable.name(frame.biz(), frame.cmd());
        RecordLog.i(TAG, "TX BF " + cmdName + " biz=" + frame.biz() + " cmd=" + frame.cmd()
                + " sid=" + frame.sid() + " len=" + encoded.length);
        if (startedCallbacks != null) {
            for (RecordControl.Callback cb : startedCallbacks) {
                mainHandler.post(cb::onStarted);
            }
        }
        mainHandler.postDelayed(timeoutTask, PROTOCOL_CMD_TIMEOUT_MS);
        link.writeBytes(encoded, error -> onProtocolWriteFailed(expected, error));
    }

    private void onProtocolTimeout(@NonNull QueuedProtocol expected) {
        List<RecordControl.Callback> callbacks;
        synchronized (protocolLock) {
            if (!protocolInFlight || protocolInFlightItem != expected) {
                return;
            }
            RecordLog.w(TAG, "Protocol command timeout sid=" + expected.frame().sid()
                    + ", advancing queue");
            protocolInFlight = false;
            protocolInFlightItem = null;
            protocolTimeoutRunnable = null;
            callbacks = expected.snapshotCallbacks();
        }
        int biz = expected.frame().biz();
        int cmd = expected.frame().cmd();
        String cmdName = RecordCommandTable.name(biz, cmd);
        RecordFault.protocolTimeout(biz, cmd, cmdName, expected.frame().sid());
        if (biz == Biz.CUSTOM.index && cmd == 5) {
            pendingDeleteNames.poll();
        }
        notifyCallbacks(callbacks, new RecordControl.Outcome.Err<>(RecordControl.Failure.TIMEOUT));
        drainProtocolQueue();
    }

    private void onProtocolWriteFailed(@NonNull QueuedProtocol expected, @NonNull String error) {
        Runnable timeoutToCancel;
        List<RecordControl.Callback> callbacks;
        synchronized (protocolLock) {
            if (!protocolInFlight || protocolInFlightItem != expected) {
                return;
            }
            timeoutToCancel = protocolTimeoutRunnable;
            protocolTimeoutRunnable = null;
            protocolInFlight = false;
            protocolInFlightItem = null;
            callbacks = expected.snapshotCallbacks();
        }
        if (timeoutToCancel != null) {
            mainHandler.removeCallbacks(timeoutToCancel);
        }
        BfFrame frame = expected.frame();
        String cmdName = RecordCommandTable.name(frame.biz(), frame.cmd());
        RecordLog.w(TAG, "Protocol BLE write failed, settling command " + cmdName
                + " biz=" + frame.biz() + " cmd=" + frame.cmd()
                + " sid=" + frame.sid() + " error=" + error);
        if (frame.biz() == Biz.CUSTOM.index && frame.cmd() == 5) {
            pendingDeleteNames.poll();
        }
        notifyCallbacks(callbacks, new RecordControl.Outcome.Err<>(RecordControl.Failure.DEVICE_ERROR));
        drainProtocolQueue();
    }

    private void notifyCallbacks(@NonNull List<RecordControl.Callback> callbacks,
                                 @NonNull RecordControl.Outcome<Void> result) {
        for (RecordControl.Callback cb : callbacks) {
            notifyCallback(cb, result);
        }
    }

    private void handleProtocolBytes(@NonNull byte[] payload) {
        BfMediaDemuxer.Slice slice;
        synchronized (protocolLock) {
            slice = sharedNotifyDemuxer.feed(payload);
        }
        consumeMediaFrames(slice.mediaFrames);
        for (byte[] raw : slice.bfFrames) {
            BfDecoded decoded = BfCodec.decode(raw);
            if (!decoded.headOk || !decoded.csOk || !decoded.complete) {
                RecordLog.w(TAG, "RX invalid BF frame len=" + raw.length
                        + " headOk=" + decoded.headOk + " csOk=" + decoded.csOk);
                continue;
            }
            String cmdName = RecordCommandTable.name(decoded.biz(), decoded.cmd());
            if (decoded.nck) {
                String errSymbol = RecordErrorCode.symbol(decoded.errorCode);
                RecordErrorCode.Category errCat = RecordErrorCode.category(decoded.errorCode);
                RecordLog.w(TAG, "RX BF NCK " + cmdName + " biz=" + decoded.biz() + " cmd=" + decoded.cmd()
                        + " sid=" + decoded.sid + " err=" + errSymbol + "(" + decoded.errorCode + ")");
                RecordFault.protocolNck(decoded.biz(), decoded.cmd(), cmdName,
                        decoded.sid, decoded.errorCode, errSymbol, errCat.name());
            } else {
                RecordLog.i(TAG, "RX BF " + cmdName + " biz=" + decoded.biz() + " cmd=" + decoded.cmd()
                        + " cmdType=" + decoded.cmdType + " sid=" + decoded.sid);
            }
            if (!decoded.nck && decoded.cmdType == BfFlags.CMD_TYPE_REQ
                    && decoded.biz() == Biz.AI.index) {
                handleIncomingAiRequest(decoded);
                continue;
            }
            if (!decoded.nck && (decoded.cmdType == BfFlags.CMD_TYPE_ACK
                    || decoded.cmdType == BfFlags.CMD_TYPE_IND)) {
                applyParsedProtocol(decoded);
            }
            if (decoded.nck && decoded.biz() == Biz.CUSTOM.index && decoded.cmd() == 5) {
                // 删除失败(NCK)：出队，避免后续 ACK 错位。
                pendingDeleteNames.poll();
            }
            if (shouldSettleProtocol(decoded)) {
                Runnable timeoutToCancel;
                List<RecordControl.Callback> callbacks = null;
                synchronized (protocolLock) {
                    timeoutToCancel = protocolTimeoutRunnable;
                    protocolTimeoutRunnable = null;
                    if (protocolInFlightItem != null) {
                        callbacks = protocolInFlightItem.snapshotCallbacks();
                    }
                    protocolInFlight = false;
                    protocolInFlightItem = null;
                }
                if (timeoutToCancel != null) {
                    mainHandler.removeCallbacks(timeoutToCancel);
                }
                if (callbacks != null && !callbacks.isEmpty()) {
                    RecordControl.Outcome<Void> outcome = decoded.nck
                            ? new RecordControl.Outcome.Err<>(mapNckFailure(decoded.errorCode))
                            : new RecordControl.Outcome.Ok<>(null);
                    notifyCallbacks(callbacks, outcome);
                }
                drainProtocolQueue();
            }
        }
    }

    /** BES 04000400 专属音视频流通道：独立 demux 后只消费媒体帧。 */
    private void handleProtocolMediaBytes(@NonNull byte[] payload) {
        BfMediaDemuxer.Slice slice;
        synchronized (protocolLock) {
            slice = protocolMediaDemuxer.feed(payload);
        }
        consumeMediaFrames(slice.mediaFrames);
        if (!slice.bfFrames.isEmpty()) {
            RecordLog.w(TAG, "RX PROTOCOL MEDIA 含非媒体 BF 帧=" + slice.bfFrames.size());
        }
    }

    /** 媒体帧统一消费：统计日志 + 交给 pendantMedia 解码落盘。 */
    private void consumeMediaFrames(@NonNull List<MediaFrame> mediaFrames) {
        if (mediaFrames.isEmpty()) {
            return;
        }
        mediaFrameLogCount += mediaFrames.size();
        if (mediaFrameLogCount <= 3 || (mediaFrameLogCount % 100) < mediaFrames.size()) {
            int opus = 0;
            int jpeg = 0;
            for (MediaFrame frame : mediaFrames) {
                if (frame.type == MediaFrame.TYPE_OPUS) {
                    opus++;
                } else if (frame.type == MediaFrame.TYPE_JPEG) {
                    jpeg++;
                }
            }
            MediaFrame first = mediaFrames.get(0);
            RecordLog.i(TAG, "RX MEDIA frames=" + mediaFrames.size()
                    + " total=" + mediaFrameLogCount
                    + " opus=" + opus
                    + " jpeg=" + jpeg
                    + " firstType=" + mediaTypeName(first.type)
                    + " firstFlags=" + PendantMediaProtocol.flagsName(first.flags)
                    + " firstSeq=" + first.seq
                    + " firstLen=" + first.payload.length);
        }
        pendantMedia.feedFrames(mediaFrames);
    }

    /**
     * ACK/NCK 一律结算当前飞行命令；IND 仅在 biz/cmd 与飞行命令一致时结算
     * （固件对 AVStatus 等 getter 会回 IND 而非 ACK）。
     */
    private boolean shouldSettleProtocol(@NonNull BfDecoded decoded) {
        if (decoded.cmdType != BfFlags.CMD_TYPE_ACK
                && decoded.cmdType != BfFlags.CMD_TYPE_NCK
                && decoded.cmdType != BfFlags.CMD_TYPE_IND) {
            return false;
        }
        synchronized (protocolLock) {
            BfFrame inflight = protocolInFlightItem != null ? protocolInFlightItem.frame() : null;
            if (!protocolInFlight || inflight == null) {
                return false;
            }
            if (inflight.biz() != decoded.biz() || inflight.cmd() != decoded.cmd()) {
                return false;
            }
            return decoded.sid == 0 || decoded.sid == inflight.sid();
        }
    }

    private void applyParsedProtocol(@NonNull BfDecoded decoded) {
        int biz = decoded.biz();
        int cmd = decoded.cmd();
        if (biz == Biz.BASE.index) {
            BaseCommandParser.parse(cmd, decoded.data);
            if (cmd == 1) {
                // CmdBond ACK 完成后第一时间上报手机网络状态（§3.8.4）：优先取上层状态，未注入时直接兜底查系统网络。
                bondCompleted = true;
                boolean effectiveOnline = lastKnownPhoneOnline != null
                        ? lastKnownPhoneOnline
                        : querySystemPhoneOnline();
                lastKnownPhoneOnline = effectiveOnline;
                lastSentPhoneOnline = effectiveOnline;
                RecordLog.i(TAG, "Queue AI CmdNetwork IND after bond online=" + effectiveOnline);
                synchronized (protocolLock) {
                    noReplyOutbox.addLast(AiCommandCodec.network(effectiveOnline));
                }
            }
            return;
        }
        if (biz == Biz.AI.index) {
            applyParsedAi(cmd, decoded.data);
            return;
        }
        if (biz == Biz.CAMERA.index) {
            applyParsedCamera(cmd, decoded.sid, decoded.data);
            return;
        }
        if (biz == Biz.WIFI.index) {
            applyParsedWifi(cmd, decoded.data);
            return;
        }
        if (biz == Biz.CUSTOM.index) {
            applyParsedCustom(cmd, decoded.data);
            return;
        }
        if (biz != Biz.DEV.index) {
            return;
        }
        Object parsed = DevCommandParser.parse(cmd, decoded.data);
        if (parsed == null) {
            return;
        }
        if (cmd == 0 || cmd == 12 || cmd == 20) {
            RecordLog.i(TAG, "RX DEV cmd=" + cmd + " raw="
                    + new String(decoded.data, StandardCharsets.UTF_8));
        }
        final RecordDeviceInfo snapshot;
        synchronized (protocolLock) {
            if (!isReady()) {
                return;
            }
            RecordDeviceInfo next = deviceInfo;
            if (parsed instanceof RecordDevModels.Info info) {
                RecordLog.i(TAG, "Parsed Info: model=" + info.model() + " fw=" + info.firmware()
                        + " buildNo=" + info.buildNo() + " isp=" + info.ispVersion()
                        + " ispBuildNo=" + info.ispBuildNo() + " emmc=" + info.emmcFirmware()
                        + " sn=" + info.sn() + " btAddr=" + info.btAddr() + " btName=" + info.btName()
                        + " bat=" + info.battery() + " charger=" + info.charger()
                        + " storage=" + info.total() + "/" + info.used() + "/" + info.free());
                next = next.withInfo(info.model(), info.firmware(), info.sn(),
                        info.btAddr(), info.btName(), info.battery(), info.charger(),
                        info.total(), info.used(), info.free(),
                        info.buildNo(), info.ispVersion(), info.ispBuildNo(), info.emmcFirmware());
            } else if (parsed instanceof RecordDevModels.Battery bat) {
                RecordLog.i(TAG, "Parsed Battery: " + bat.level());
                next = next.withBattery(bat.level());
            } else if (parsed instanceof RecordDevModels.Charger charger) {
                RecordLog.i(TAG, "Parsed Charger: " + charger.state());
                next = next.withCharger(charger.state());
            } else if (parsed instanceof RecordDevModels.Storage storage) {
                RecordLog.i(TAG, "Parsed Storage: total=" + storage.total()
                        + " used=" + storage.used() + " free=" + storage.free());
                next = next.withStorage(storage.total(), storage.used(), storage.free());
            } else if (parsed instanceof RecordDevModels.DeviceId id) {
                RecordLog.i(TAG, "Parsed DeviceId: sn=" + id.sn() + " mac=" + id.mac());
                next = next.withDeviceId(id.sn(), id.mac());
            } else if (parsed instanceof RecordDevModels.IntValue iv) {
                if (cmd == 7) {
                    next = next.withTouchDetection(iv.value());
                } else if (cmd == 13) {
                    next = next.withHallDetection(iv.value());
                } else if (cmd == 18) {
                    RecordLog.i(TAG, "Parsed Temperature: " + iv.value());
                    next = next.withTemperature(iv.value());
                } else if (cmd == 19) {
                    RecordLog.i(TAG, "Parsed HallStatus: " + iv.value()
                            + (iv.value() == 1 ? " (open)" : " (closed)"));
                    next = next.withHallStatus(iv.value());
                }
            } else if (parsed instanceof RecordDevModels.TextValue tv && cmd == 14) {
                next = next.withBluetoothName(tv.value());
            }
            deviceInfo = next;
            snapshot = next;
        }
        for (RecordSessionObserver session : sessionObservers) {
            mainHandler.post(() -> session.onDeviceInfoUpdated(snapshot));
        }
        notifyControlEvent(new RecordControl.Event.DeviceInfoChanged(snapshot));
    }

    /** 直接发送无需设备应答的 BF 帧（IND 或回复设备 REQ 的 ACK/NCK），不阻塞请求队列。 */
    private void sendProtocolFrameImmediate(@NonNull BfFrame frame, boolean stampSid) {
        BfFrame toSend = frame;
        if (stampSid) {
            int nextSid;
            synchronized (protocolLock) {
                nextSid = protocolSid;
                protocolSid = (protocolSid % 127) + 1;
            }
            toSend = BfFrame.build(frame.biz(), frame.cmd())
                    .ver(frame.ver())
                    .bizVer(frame.bizVer())
                    .sid(nextSid)
                    .dataType(frame.dataType())
                    .cmdType(frame.cmdType())
                    .reqType(frame.reqType())
                    .bigData(frame.bigData())
                    .data(frame.data())
                    .build();
        }
        byte[] encoded = BfCodec.encode(toSend);
        RecordLog.i(TAG, "TX BF immediate biz=" + toSend.biz() + " cmd=" + toSend.cmd()
                + " cmdType=" + toSend.cmdType() + " sid=" + toSend.sid()
                + " len=" + encoded.length);
        link.writeBytes(encoded);
    }

    /** 处理设备端主动发起的 AI (biz 7) REQ（§3.8.2 CmdAiSessionOpen / §3.8.3 CmdAiSessionStop）。 */
    private void handleIncomingAiRequest(@NonNull BfDecoded decoded) {
        int cmd = decoded.cmd();
        Object parsed = AiCommandParser.parse(cmd, decoded.data);
        if (cmd == 0 && parsed instanceof RecordAiModels.SessionOpenReq req) {
            RecordLog.i(TAG, "RX AI CmdAiSessionOpen REQ sid=" + decoded.sid
                    + " sessionId=" + req.sessionId() + " avType=" + req.avType());
            if (aiSessionState.isInSession()) {
                RecordLog.w(TAG, "AI session already active, replying NCK(ERR_BUSY)");
                sendProtocolFrameImmediate(
                        AiCommandCodec.aiSessionOpenNck(
                                decoded.sid, decoded.ver, decoded.bizVer, RecordErrorCode.ERR_BUSY),
                        false);
                return;
            }
            if (manualAiSessionOpenReply) {
                synchronized (protocolLock) {
                    pendingAiOpenReq = new PendingAiOpenReq(
                            decoded.sid, decoded.ver, decoded.bizVer,
                            req.sessionId(), req.avType());
                }
                for (RecordSessionObserver session : sessionObservers) {
                    mainHandler.post(() -> session.onAiSessionOpenRequested(req.sessionId(), req.avType()));
                }
                notifyControlEvent(new RecordControl.Event.AiSessionOpenRequested(
                        req.sessionId(), req.avType()));
                return;
            }
            if (Boolean.FALSE.equals(lastKnownPhoneOnline)) {
                RecordLog.w(TAG, "Phone offline, replying NCK(ERR_NOT_READY)");
                sendProtocolFrameImmediate(
                        AiCommandCodec.aiSessionOpenNck(
                                decoded.sid, decoded.ver, decoded.bizVer, RecordErrorCode.ERR_NOT_READY),
                        false);
                return;
            }
            completeAiSessionOpen(
                    new PendingAiOpenReq(decoded.sid, decoded.ver, decoded.bizVer,
                            req.sessionId(), req.avType()),
                    true);
            return;
        }
        if (cmd == 1 && parsed instanceof RecordAiModels.SessionStopReq req) {
            RecordLog.i(TAG, "RX AI CmdAiSessionStop REQ sid=" + decoded.sid
                    + " sessionId=" + req.sessionId() + " reason=" + req.reason());
            sendProtocolFrameImmediate(
                    AiCommandCodec.aiSessionStopAck(decoded.sid, decoded.ver, decoded.bizVer),
                    false);
            boolean hostStreamRequested;
            synchronized (protocolLock) {
                pendingAiOpenReq = null;
                hostStreamRequested = avStreamRequestedByHost;
            }
            aiSessionState = aiSessionState.withSessionStopped(req.reason());
            // AV 流仍在运行或宿主主动保流时，CmdAiSessionStop 仅代表本轮 Q&A 说话结束，不关闭 AV 流与媒体主轨。
            if (!hostStreamRequested) {
                stopStreamOnlyCaptureIfIdle("CmdAiSessionStop");
            }
            for (RecordSessionObserver session : sessionObservers) {
                mainHandler.post(() -> session.onAiSessionStopRequested(req.sessionId(), req.reason()));
            }
            notifyControlEvent(new RecordControl.Event.AiSessionStopRequested(
                    req.sessionId(), req.reason()));
            notifyAiSessionStatus(RecordAiSessionState.STATUS_IDLE);
        }
    }

    /** AI (biz 7) ACK/IND 解析：CmdAiSessionStatus(3)、CmdAiEnable(4)、CmdAiSessionEnd(5)。 */
    private void applyParsedAi(int cmd, @Nullable byte[] data) {
        if (cmd == 5) {
            RecordLog.i(TAG, "Parsed CmdAiSessionEnd ACK");
            aiSessionState = aiSessionState.withStatus(RecordAiSessionState.STATUS_IDLE);
            if (!isAvStreamRequestedByHost()) {
                stopStreamOnlyCaptureIfIdle("CmdAiSessionEnd");
            }
            notifyAiSessionStatus(RecordAiSessionState.STATUS_IDLE);
            return;
        }
        Object parsed = AiCommandParser.parse(cmd, data);
        if (parsed instanceof RecordAiModels.SessionStatus ss) {
            RecordLog.i(TAG, "Parsed CmdAiSessionStatus: status=" + ss.status());
            aiSessionState = aiSessionState.withStatus(ss.status());
            if (ss.status() == RecordAiSessionState.STATUS_ACTIVE) {
                startPendantStreamOnlyIfIdle();
            } else {
                boolean hostStreamRequested;
                synchronized (protocolLock) {
                    pendingAiOpenReq = null;
                    hostStreamRequested = avStreamRequestedByHost;
                }
                if (!hostStreamRequested) {
                    stopStreamOnlyCaptureIfIdle("AiSessionStatusIdle");
                }
            }
            notifyAiSessionStatus(ss.status());
            return;
        }
        if (parsed instanceof RecordAiModels.AiEnabled ae) {
            RecordLog.i(TAG, "Parsed CmdAiEnable: enabled=" + ae.enabled());
            aiSessionState = aiSessionState.withAiEnabled(ae.enabled());
            for (RecordSessionObserver session : sessionObservers) {
                mainHandler.post(() -> session.onAiEnableUpdated(ae.enabled()));
            }
            notifyControlEvent(new RecordControl.Event.AiEnableChanged(ae.enabled()));
        }
    }

    private void notifyAiSessionStatus(int status) {
        for (RecordSessionObserver session : sessionObservers) {
            mainHandler.post(() -> session.onAiSessionStatusUpdated(status));
        }
        notifyControlEvent(new RecordControl.Event.AiSessionStatusChanged(status));
    }

    private void applyParsedCamera(int cmd, int sid, @Nullable byte[] data) {
        if (cmd == 12) {
            avStartSid = sid;
            avStartPendingElapsedMs = SystemClock.elapsedRealtime();
            RecordLog.i(TAG, "Parsed AVStart ACK sid=" + sid);
            return;
        }
        if (cmd == 6) {
            avStartPendingElapsedMs = 0L;
            avStartSid = 0;
            MediaCaptureMode mode;
            synchronized (protocolLock) {
                mode = captureMode;
            }
            RecordLog.i(TAG, "Parsed AVStop ACK captureMode=" + mode);
            if (mode == MediaCaptureMode.DEBUG_FILE_RECORD) {
                scheduleAvStopDrain("AVStopACK");
            } else if (mode == MediaCaptureMode.AI_STREAM_ONLY) {
                stopStreamOnlyCaptureIfIdle("AVStopACK");
            }
            return;
        }
        if (cmd == 4) {
            RecordLog.i(TAG, "Parsed Live ACK");
            return;
        }
        Object parsed = CameraCommandParser.parse(cmd, data);
        if (parsed instanceof RecordCameraModels.AvParams params) {
            RecordAvParams next = new RecordAvParams(params.audioRate(), params.videoFps());
            RecordLog.i(TAG, "Parsed AVParams: audioRate=" + next.audioRate()
                    + " videoFps=" + next.videoFps());
            avParams = next;
            for (RecordSessionObserver session : sessionObservers) {
                mainHandler.post(() -> session.onAvParamsUpdated(next));
            }
            return;
        }
        if (parsed instanceof RecordCameraModels.AvStatus status) {
            RecordAvStatus next = new RecordAvStatus(status.status(), status.avType(), status.duration());
            RecordLog.i(TAG, "Parsed AVStatus: status=" + next.status()
                    + " avType=" + next.avType() + " duration=" + next.duration() + " sid=" + sid);
            long pendingStartMs = avStartPendingElapsedMs;
            if (next.status() == 1) {
                avStartPendingElapsedMs = SystemClock.elapsedRealtime();
                if (sid != 0) {
                    avStartSid = sid;
                }
            } else if (next.status() == 2) {
                avStartPendingElapsedMs = 0L;
            } else if (next.status() == 0
                    && next.duration() == 0
                    && pendingStartMs > 0L
                    && (SystemClock.elapsedRealtime() - pendingStartMs) < AV_START_PENDING_GUARD_MS
                    && avStartSid != 0
                    && sid != 0
                    && sid != avStartSid) {
                // 固件在 CmdAVStart 回 status=1 后主循环尚未置 s_running=1，并发 CmdAVStatus GET 会瞬态回 status=0；
                // 在协议层直接过滤该瞬态抖动，向外保持单调一致的 AV 状态事件。
                RecordLog.i(TAG, "Ignore transient AVStatus status=0 during AVStart (sid=" + sid
                        + " avStartSid=" + avStartSid + ")");
                return;
            } else if (next.status() == 0) {
                avStartPendingElapsedMs = 0L;
            }
            avStatus = next;
            if (next.status() == 1 || next.status() == 2) {
                int inferredHall = next.avType() == 0 ? 1 : 0;
                RecordDeviceInfo prevInfo = deviceInfo;
                if (prevInfo.hallStatus() != inferredHall) {
                    RecordDeviceInfo syncedInfo = prevInfo.withHallStatus(inferredHall);
                    deviceInfo = syncedInfo;
                    for (RecordSessionObserver session : sessionObservers) {
                        mainHandler.post(() -> session.onDeviceInfoUpdated(syncedInfo));
                    }
                }
            }
            if (next.status() == 0) {
                pendantMedia.clearLatestJpegFrame();
            }
            // 若当前处于自治短开 AV 拍照流程，按 AVStatus 实时反馈快速结算（合盖/拒启）且不向外部发射伪环境流事件
            if (cameraCoordinator.isTransientPhotoAvActive()) {
                if (next.status() == 2 && next.avType() == 1) {
                    RecordLog.w(TAG, "captureLatestPhoto: transient AV started audio-only (cover closed)");
                    failPendingPhoto(
                            RecordPhotoFailure.CAMERA_COVERED,
                            "Camera cover is closed (audio-only mode)",
                            true);
                    return;
                }
                if (next.status() == 0) {
                    RecordLog.w(TAG, "captureLatestPhoto: transient AV rejected/stopped before frame");
                    failPendingPhoto(
                            RecordPhotoFailure.FAILED,
                            "Device could not start camera stream",
                            false);
                    stopPendantCaptureNow();
                    return;
                }
                syncPendantCaptureWithAvStatus(next.status());
                return;
            }
            if (cameraCoordinator.isTransientPhotoStopping() && next.status() == 0) {
                clearTransientPhotoStopping();
                syncPendantCaptureWithAvStatus(0);
                return;
            }
            syncPendantCaptureWithAvStatus(next.status());
            for (RecordSessionObserver session : sessionObservers) {
                mainHandler.post(() -> session.onAvStatusUpdated(next));
            }
            notifyControlEvent(new RecordControl.Event.AvStatusChanged(next));
            return;
        }
        if (parsed instanceof RecordCameraModels.LiveStatus live) {
            RecordLog.i(TAG, "Parsed LiveStatus: status=" + live.status());
            for (RecordSessionObserver session : sessionObservers) {
                mainHandler.post(() -> session.onLiveStatusUpdated(live.status()));
            }
        }
    }

    @NonNull
    private static RecordControl.Failure mapNckFailure(int errorCode) {
        return switch (errorCode) {
            case RecordErrorCode.ERR_BUSY, RecordErrorCode.ERR_NOT_READY -> RecordControl.Failure.NOT_READY;
            case 8, 9, 10 -> RecordControl.Failure.UNSUPPORTED_CAPABILITY;
            case RecordErrorCode.ERR_BAD_PARAM, 13, 14, 15, 18 -> RecordControl.Failure.REJECTED;
            default -> RecordControl.Failure.DEVICE_ERROR;
        };
    }

    private void applyParsedWifi(int cmd, @Nullable byte[] data) {
        Object parsed = WifiCommandParser.parse(cmd, data);
        if (parsed instanceof RecordWifiModels.WifiStartAck ack) {
            RecordLog.i(TAG, "Parsed WifiStart ACK: mac=" + ack.mac()
                    + " ssid=" + ack.ssid());
            return;
        }
        if (parsed instanceof RecordWifiModels.WifiStatus status) {
            RecordWifiStatus next = new RecordWifiStatus(
                    status.mode(), status.status(), status.cause(), status.httpd(),
                    status.ssid(), status.passwd(), status.ip());
            RecordLog.i(TAG, "Parsed WifiStatus: mode=" + next.mode()
                    + " status=" + next.status() + " cause=" + next.cause()
                    + " ssid=" + next.ssid() + " ip=" + next.ip()
                    + " httpd=" + next.httpd());
            wifiStatus = next;
            maybeStartMediaDownload(next);
            handleWifiForDownload(next);
            for (RecordSessionObserver session : sessionObservers) {
                mainHandler.post(() -> session.onWifiStatusUpdated(next));
            }
            notifyControlEvent(new RecordControl.Event.WifiStatusChanged(next));
        }
    }

    /** CUSTOM (biz 5) 应答/上报：录音状态、停止文件信息、录音数量、删除结果。 */
    private void applyParsedCustom(int cmd, @Nullable byte[] data) {
        Object parsed = CustomCommandParser.parse(cmd, data);

        if (parsed instanceof RecordCustomModels.AudioFile af) { // CmdRecordStop ACK
            RecordLog.i(TAG, "Parsed RecordStop: filename=" + af.filename()
                    + " size=" + af.size() + " duration=" + af.duration() + " url=" + af.url());
            for (RecordSessionObserver session : sessionObservers) {
                mainHandler.post(() -> session.onDeviceRecordStopped(
                        af.filename(), af.duration(), af.url()));
            }
            return;
        }
        if (parsed instanceof RecordCustomModels.RecordStatus rs) { // CmdRecordStatus ACK/IND
            RecordDeviceRecordStatus next = new RecordDeviceRecordStatus(
                    rs.status(), rs.duration(), rs.filename());
            recordStatus = next;
            RecordLog.i(TAG, "Parsed RecordStatus: status=" + next.status()
                    + " duration=" + next.durationSec() + " file=" + next.filename());
            for (RecordSessionObserver session : sessionObservers) {
                mainHandler.post(() -> session.onDeviceRecordStatusUpdated(next));
            }
            notifyControlEvent(new RecordControl.Event.RecordStatusChanged(next));
            return;
        }
        if (parsed instanceof RecordCustomModels.Count count) { // CmdGetAudioCount ACK
            int n = (int) count.count();
            RecordLog.i(TAG, "Parsed GetAudioCount: " + n);
            for (RecordSessionObserver session : sessionObservers) {
                mainHandler.post(() -> session.onDeviceRecordCountUpdated(n));
            }
            return;
        }
        if (cmd == 5) { // CmdAudioFileDelete ACK（无载荷）
            String name = pendingDeleteNames.poll();
            if (name == null) {
                name = "";
            }
            RecordLog.i(TAG, "Parsed AudioFileDelete ACK: " + name);
            final String deletedName = name;
            for (RecordSessionObserver session : sessionObservers) {
                mainHandler.post(() -> session.onDeviceRecordDeleted(deletedName));
            }
        }
    }
}