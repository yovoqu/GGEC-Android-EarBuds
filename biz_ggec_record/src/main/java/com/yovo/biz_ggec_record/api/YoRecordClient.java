package com.yovo.biz_ggec_record.api;

import android.view.Surface;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.yovo.biz_ggec_record.model.RecordAiSessionState;
import com.yovo.biz_ggec_record.model.RecordAudioCodec;
import com.yovo.biz_ggec_record.model.RecordAvParams;
import com.yovo.biz_ggec_record.model.RecordAvStatus;
import com.yovo.biz_ggec_record.model.RecordDeviceInfo;
import com.yovo.biz_ggec_record.model.RecordPhotoFailure;
import com.yovo.biz_ggec_record.model.RecordVideoCodec;
import com.yovo.biz_ggec_record.model.RecordWifiStatus;

import java.io.File;
import java.util.Collections;
import java.util.List;
import java.util.Objects;

/**
 * Ambiq BLE 音视频会话。
 * 调用方只提交业务动作和接收观察者事件，不接触 GATT、特征 UUID 或 lib_bluetooth。
 */
public interface YoRecordClient {

    /**
     * 连接设备。
     *
     * @param macAddress 设备 MAC
     * @param deviceCode 录音文件命名用的设备标识（型号/广播名），可为 {@code null}（命名回落 UNKNOWN）
     */
    void connect(@NonNull String macAddress, @Nullable String deviceCode);

    /** 兼容重载：不提供设备标识，录音文件命名回落 UNKNOWN。 */
    default void connect(@NonNull String macAddress) {
        connect(macAddress, null);
    }

    void disconnect();

    void close();

    boolean isReady();

    void setConnectionObserver(@Nullable RecordConnectionObserver observer);

    default void addConnectionObserver(@NonNull RecordConnectionObserver observer) {
        setConnectionObserver(observer);
    }

    default void removeConnectionObserver(@NonNull RecordConnectionObserver observer) {
    }

    void setSessionObserver(@Nullable RecordSessionObserver observer);

    default void addSessionObserver(@NonNull RecordSessionObserver observer) {
        setSessionObserver(observer);
    }

    default void removeSessionObserver(@NonNull RecordSessionObserver observer) {
    }

    /** 传入 TextureView/SurfaceView 的 Surface；传 null 停止视频输出。 */
    void setVideoSurface(@Nullable Surface surface);

    /**
     * 传入 Surface 及窗口像素尺寸（RTSP/LibVLC 需要 setWindowSize）。
     * 默认忽略尺寸并回落到 {@link #setVideoSurface(Surface)}。
     */
    default void setVideoSurface(@Nullable Surface surface, int width, int height) {
        setVideoSurface(surface);
    }

    /** 直接启动指定 RTSP URL 预览（用于无 BLE 设备直连测试或手动切流）。 */
    void startRtspPreview(@NonNull String rtspUrl);

    void setVideoCodec(@NonNull RecordVideoCodec codec);

    void setAudioConfig(@NonNull RecordAudioCodec codec, int sampleRateHz, int channelCount);

    void setMuted(boolean muted);

    /** 向设备 RX 特征写入 US-ASCII 文本。未就绪时忽略。 */
    void sendText(@NonNull String text);

    /** 向设备 RX/协议写特征直接写入原始字节（不封装 BF 帧）。未就绪时忽略。 */
    default void sendRawBytes(@NonNull byte[] payload) {
    }

    /**
     * 调试/直连：不经 BLE Control TX，直接用 RTSP URL 开预览。
     * 非法 URL 时通过 {@link RecordSessionObserver#onSessionError} 回报。
     */
    void previewRtsp(@NonNull String url);

    /** 停止 RTSP 预览（只停播放，**不断开 BLE 连接**）。 */
    default void stopRtspPreview() {
    }

    /**
     * 边预览边录制：旁路封装当前压缩码流为 MP4。
     * 默认写入应用专属目录 {@code record/<设备标识>_av_<yyyyMMdd_HHmmss>.mp4}；
     * 未提供设备标识时回落 {@code UNKNOWN_av_<yyyyMMdd_HHmmss>.mp4}。
     * 未就绪或已在录制时通过 {@link RecordSessionObserver#onRecordingFailed} 回报。
     */
    void startRecording();

    /**
     * 录制到指定绝对路径；父目录不存在时会尝试创建。
     *
     * @param absolutePath 目标文件绝对路径（建议以 .mp4 结尾）
     */
    void startRecording(@NonNull String absolutePath);

    void stopRecording();

    boolean isRecording();

    @NonNull
    default RecordDeviceInfo deviceInfo() {
        return RecordDeviceInfo.empty();
    }

    default void refreshDeviceInfo() {
    }

    default void setHallDetection(boolean enabled) {
    }

    default void setTouchDetection(boolean enabled) {
    }

    default void setBluetoothName(@NonNull String name) {
    }

    default void factoryReset() {
    }

    /** 最近一次 CAMERA CmdAVParams（11）快照。 */
    @NonNull
    default RecordAvParams avParams() {
        return RecordAvParams.empty();
    }

    /** 最近一次 CAMERA CmdAVStatus（13）快照。 */
    @NonNull
    default RecordAvStatus avStatus() {
        return RecordAvStatus.empty();
    }

    /**
     * 当前是否处于对外持续 AV 环境媒体流活跃态。
     * <p>瞬时按需拍照（{@link #acquireCameraImage}）短开 AV 拉帧期间应返回 {@code false}，
     * 防止上层误判为持续环境流。</p>
     */
    default boolean isContinuousAvStreamActive() {
        return avStatus().isActive();
    }

    /** 查询 AI 音视频流参数（§3.7.12 CmdAVParams get）。 */
    default void refreshAvParams() {
    }

    /**
     * 设置 AI 音视频流参数（§3.7.12 CmdAVParams set）。
     *
     * @param audioRateKbps 音频码率 kbps
     * @param videoFps      视频帧率
     */
    default void setAvParams(int audioRateKbps, double videoFps) {
    }

    /** 启动 AI 音视频流（§3.7.13 CmdAVStart）。 */
    default void startAvStream() {
    }

    /** 停止直播/录像/音视频流（§3.7.7 CmdStop）。 */
    default void stopAvStream() {
    }

    /** 查询 AI 音视频流状态（§3.7.14 CmdAVStatus）。 */
    default void refreshAvStatus() {
    }

    /** 开启直播模式（§3.7.5 CmdLive 4）。 */
    default void startLive() {
    }

    /** 停止直播/录像（§3.7.7 CmdStop 6）。 */
    default void stopLive() {
    }

    /** 查询直播状态（§3.7.15 CmdLiveStatus 14）。 */
    default void refreshLiveStatus() {
    }

    /** 最近一次 WIFI CmdStatus（0）快照。 */
    @NonNull
    default RecordWifiStatus wifiStatus() {
        return RecordWifiStatus.empty();
    }

    /**
     * 启动设备 WiFi STA 配网（§3.4 CmdStart）。
     *
     * @param ssid     目标热点 SSID
     * @param password 热点密码（可为空）
     */
    default void wifiStaStart(@NonNull String ssid, @Nullable String password) {
    }

    /** 查询设备 WiFi 状态（§3.4 CmdStatus）。 */
    default void refreshWifiStatus() {
    }

    /** 仅断开设备 WiFi（WIFI CmdStop，cmd=2）。 */
    default void wifiStaStop() {
    }

    /** 关闭设备 http server 并断开 WiFi（WIFI CmdHttpStop，cmd=4）。 */
    default void wifiHttpStop() {
    }

    /** 设备端开始录音（CUSTOM CmdRecordStart）。 */
    default void recordStart() {
    }

    /** 设备端停止录音（CUSTOM CmdRecordStop，ACK 返回文件信息）。 */
    default void recordStop() {
    }

    /** 查询设备端录音状态（CUSTOM CmdRecordStatus）。 */
    default void refreshRecordStatus() {
    }

    /** 查询设备端录音数量（CUSTOM CmdGetAudioCount）。 */
    default void refreshRecordCount() {
    }

    /** 删除设备端录音文件（CUSTOM CmdAudioFileDelete）。 */
    default void deleteRecordFile(@NonNull String filename) {
    }

    // -------------------------------------------------------------------------
    // AI 对话会话（CG01 AI 吊坠协议 v1.04 §3.8）
    // -------------------------------------------------------------------------

    /** 最近一次 AI 会话状态快照。 */
    @NonNull
    default RecordAiSessionState aiSessionState() {
        return RecordAiSessionState.empty();
    }

    /** 主动上报手机网络状态（AI CmdNetwork 2, IND U8，无设备应答）。 */
    default void sendPhoneNetworkState(boolean online) {
    }

    /** 查询当前 AI 会话状态（AI CmdAiSessionStatus 3）。 */
    default void refreshAiSessionStatus() {
    }

    /** 查询 AI 开关状态（AI CmdAiEnable 4 get）。 */
    default void refreshAiEnable() {
    }

    /** 设置 AI 开关状态（AI CmdAiEnable 4 set）。 */
    default void setAiEnable(boolean enabled) {
    }

    /** APP 主动通知设备结束当前 AI 会话（AI CmdAiSessionEnd 5）。 */
    default void endAiSession() {
    }

    /**
     * APP 主动发起 AI 语音对话时启动设备 AV 流（纯内存流式接收音频 + 缓存最新 JPEG，不落盘）。
     * 若 AV 流尚未启动，会自动下发 {@code CmdAVStart}。
     */
    default void startAppAiStream() {
    }

    /**
     * APP 主动结束 AI 语音对话时停止由本次 AI 会话启动的 AV 流与本地流式接收。
     */
    default void stopAppAiStream() {
    }

    /**
     * 应答设备端发起的 CmdAiSessionOpen（0）：ACK。
     * 若无挂起请求则忽略。
     */
    default void acceptAiSessionOpen() {
    }

    /**
     * 应答设备端发起的 CmdAiSessionOpen（0）：NCK 并携带错误码（如 ErrBusy=11 / ErrNotReady=16）。
     * 若无挂起请求则忽略。
     */
    default void rejectAiSessionOpen(int errorCode) {
    }

    /**
     * 设置是否由外部接管 CmdAiSessionOpen（0）的 ACK/NCK 决策。
     * 为 false（默认）时，SDK 按当前状态自动应答（已在会话中→NCK ErrBusy，否则 ACK）。
     */
    default void setManualAiSessionOpenReply(boolean manual) {
    }

    /** AI 对话模式实时 PCM16 单声道音频流监听（不落盘）。 */
    interface AiAudioStreamListener {
        void onPcm16(@NonNull byte[] pcm16Mono, int sampleRateHz);
    }

    /** AI 对话模式实时自适应 JPEG 图片流监听（每拼装完一张有效图片即推送）。 */
    interface AiImageStreamListener {
        void onJpeg(@NonNull byte[] jpegBytes, long timestampMs);
    }

    /** 获取摄像头画面时的帧新鲜度策略。 */
    enum CameraImageFreshness {
        /** 优先 0ms 复用实时图像流中尚未超过 maxAgeMs 的最新帧；无新鲜帧时自动回退至按需采集。 */
        PREFER_RECENT,
        /** 跳过内存缓存，强制等待下一帧或按需短时拉起 AV 流抓取全新画面。 */
        FRESH_CAPTURE
    }

    /** 摄像头画面的实际采集来源。 */
    enum CameraImageSource {
        /** 直接复用活跃实时图像流内存缓存（0ms 零额外 BLE 指令）。 */
        LIVE_STREAM_CACHE,
        /** 等待流下一帧或短时按需拉起 AV 流采集的新帧。 */
        ON_DEMAND_CAPTURE
    }

    /** 获取设备摄像头画面的异步回调（包含帧新鲜度与采集来源元数据）。 */
    interface CameraImageCallback {
        void onImage(
                @NonNull byte[] jpegBytes,
                long capturedAtMs,
                long frameAgeMs,
                @NonNull CameraImageSource source);

        void onFailure(@NonNull RecordPhotoFailure failure, @NonNull String detail);
    }

    /** 获取设备最新一帧实时照片（复用 AV 流 JPEG）的异步回调。 */
    interface RecordPhotoCallback {
        void onPhoto(@NonNull byte[] jpegBytes, long capturedAtMs);

        void onFailure(@NonNull RecordPhotoFailure failure, @NonNull String detail);
    }

    /** 注册/注销 AI 对话模式实时上行 PCM16 监听。 */
    default void setAiAudioStreamListener(@Nullable AiAudioStreamListener listener) {
    }

    /** 注册/注销 AI 对话模式实时自适应 JPEG 图片流监听。 */
    default void setAiImageStreamListener(@Nullable AiImageStreamListener listener) {
    }

    /** 同步读取当前内存缓存的最新一张 JPEG 字节；尚无缓存返回 null。 */
    @Nullable
    default byte[] latestAiJpegBytes() {
        return null;
    }

    /**
     * 按新鲜度策略获取设备当前摄像头画面（绝不自动落盘至手机相册或设备闪存）：
     * <ul>
     *   <li>{@link CameraImageFreshness#PREFER_RECENT}：当存在不超过 {@code maxAgeMs} 的最新流帧时，
     *       0ms 直接返回 {@link CameraImageSource#LIVE_STREAM_CACHE}，不发送额外 BLE 指令；</li>
     *   <li>{@link CameraImageFreshness#FRESH_CAPTURE} 或无新鲜缓存帧：若 AV 流已运行则等待下一帧，
     *       若设备空闲则自治短时拉起纯内存 AV 流抓取首帧后自动停流复原，返回 {@link CameraImageSource#ON_DEMAND_CAPTURE}；</li>
     *   <li>断连、滑盖遮挡、会议录音或独立音频会话冲突时返回结构化 {@link RecordPhotoFailure}。</li>
     * </ul>
     */
    default void acquireCameraImage(
            @NonNull CameraImageFreshness freshness,
            long maxAgeMs,
            @NonNull CameraImageCallback callback) {
        Objects.requireNonNull(freshness, "freshness");
        Objects.requireNonNull(callback, "callback");
        captureLatestPhoto(new RecordPhotoCallback() {
            @Override
            public void onPhoto(@NonNull byte[] jpegBytes, long capturedAtMs) {
                callback.onImage(jpegBytes, capturedAtMs, 0L, CameraImageSource.ON_DEMAND_CAPTURE);
            }

            @Override
            public void onFailure(@NonNull RecordPhotoFailure failure, @NonNull String detail) {
                callback.onFailure(failure, detail);
            }
        });
    }

    /**
     * 获取设备当前画面（复用 AV 流最新一张有效 JPEG）：
     * <ul>
     *   <li>AV 视频流运行中：优先 0ms 返回最新缓存帧，尚在首帧预热期则等待下一帧到达；</li>
     *   <li>设备空闲且摄像头未遮挡：在 SDK 内自治短时拉起纯流式 AV 取首帧后自动停流复原，不落盘、不干扰外部状态；</li>
     *   <li>滑盖关闭/会议录音冲突/断连等异常一律返回结构化 {@link RecordPhotoFailure}。</li>
     * </ul>
     */
    default void captureLatestPhoto(@NonNull RecordPhotoCallback callback) {
        callback.onFailure(RecordPhotoFailure.FAILED, "unsupported");
    }

    // -------------------------------------------------------------------------
    // 规范化设备管理接口（对齐 HS / WY Biz 规范）
    // -------------------------------------------------------------------------

    @NonNull
    default RecordControl.State connection() {
        return isReady() ? RecordControl.State.READY : RecordControl.State.IDLE;
    }

    @NonNull
    default RecordDevice.Snapshot snapshot() {
        return RecordDevice.Snapshot.empty(connection());
    }

    default void watch(@NonNull RecordControl.Listener listener) {
    }

    default void unwatch(@NonNull RecordControl.Listener listener) {
    }

    default void watchEvents(@NonNull RecordControl.EventListener listener) {
    }

    default void unwatchEvents(@NonNull RecordControl.EventListener listener) {
    }

    /** 显式拉取全部基础设备信息（7 项 Dev.* 查询），全部回包后回调结果。 */
    default void fetchDeviceInfo(@NonNull RecordControl.Callback callback) {
        callback.onResult(new RecordControl.Outcome.Err<>(RecordControl.Failure.UNSUPPORTED_CAPABILITY));
    }

    /** 显式拉取设备端录音状态。 */
    default void fetchRecordStatus(@NonNull RecordControl.Callback callback) {
        callback.onResult(new RecordControl.Outcome.Err<>(RecordControl.Failure.UNSUPPORTED_CAPABILITY));
    }

    /** 显式拉取 AV 流状态。 */
    default void fetchAvStatus(@NonNull RecordControl.Callback callback) {
        callback.onResult(new RecordControl.Outcome.Err<>(RecordControl.Failure.UNSUPPORTED_CAPABILITY));
    }

    /** 显式拉取 WiFi 状态。 */
    default void fetchWifiStatus(@NonNull RecordControl.Callback callback) {
        callback.onResult(new RecordControl.Outcome.Err<>(RecordControl.Failure.UNSUPPORTED_CAPABILITY));
    }

    default void write(@NonNull RecordDevice.Capability capability,
                       @NonNull RecordControl.Value value,
                       @NonNull RecordControl.Callback callback) {
        callback.onResult(new RecordControl.Outcome.Err<>(RecordControl.Failure.UNSUPPORTED_CAPABILITY));
    }

    default void perform(@NonNull RecordControl.Action action,
                         @NonNull RecordControl.Callback callback) {
        callback.onResult(new RecordControl.Outcome.Err<>(RecordControl.Failure.UNSUPPORTED_CAPABILITY));
    }

    /** 调试：连接后手动请求 MTU（ATT Exchange MTU）。 */
    default void requestMtu(int mtu) {
    }

    /** 开始 OTA（OTA CmdStart）。 */
    default void otaStart() {
    }

    /** 开始 OTA，指定类型：0=镜像(系统)升级，1=应用升级（OTA CmdStart U8）。 */
    default void otaStart(int mode) {
    }

    /** 结束 OTA（OTA CmdStop，reason=0 表示文件传输完毕结束）。 */
    default void otaStop() {
    }

    /** 启动设备 WiFi http 服务（WIFI CmdHttpStart，STA ssid/password），用于“应用升级”前置。 */
    default void wifiHttpStart(@NonNull String ssid, @Nullable String password) {
    }

    /** 设置会议录音下载事件观察者（主线程派发）。 */
    default void setMediaDownloadObserver(@Nullable RecordMediaDownloadObserver observer) {
    }

    default void removeMediaDownloadObserver(@NonNull RecordMediaDownloadObserver observer) {
    }

    /**
     * 下载设备会议录音：一条 {@code CmdHttpStart(3)} STA 指令（参数同 CmdStart 的 ssid/passwd）
     * 启动设备 WiFi + http server；收到携带 ip 的 {@code CmdStatus} 后，先拉取
     * {@code http://ip:8080/api/file/download?path=/mnt/sdcard/.media_manifest.json}，
     * 解析 {@code audios[]} 的 url，再逐个下载
     * {@code http://ip:8080/api/file/download?path=/mnt/sdcard/ + url}。
     *
     * <p>进度经 {@link #setMediaDownloadObserver} 回调；结果文件落在 {@code targetDir}。</p>
     *
     * @param ssid     手机热点 / 同一 AP 的 SSID
     * @param password 热点密码（可为空）
     * @param targetDir 下载落盘目录；为 {@code null} 时用应用私有目录 {@code recordDownload/}
     */
    default void startMediaDownload(@NonNull String ssid, @Nullable String password,
                                    @Nullable File targetDir) {
    }

    /** 取消正在进行的录音下载。 */
    default void cancelMediaDownload() {
    }

    /** 设置是否开启开发者调试落盘模式（默认 false：常规 AI 伴随与对话仅走纯内存流式，不写本地 PCM/JPEG）。 */
    default void setDebugFileCaptureEnabled(boolean enabled) {
    }

    /** 是否已开启开发者调试落盘模式。 */
    default boolean isDebugFileCaptureEnabled() {
        return false;
    }

    /** 挂件 PCM 落盘目录（优先 SD 卡 {@code /GGECRecord/audioimg}）。 */
    @NonNull
    default File pendantStorageDirectory() {
        return new File("");
    }

    /** 当前落盘目录下的 PCM 文件，按修改时间新→旧。 */
    @NonNull
    default List<File> listPendantPcmFiles() {
        return Collections.emptyList();
    }

    /** AV 调试媒体（图片+音频）文件列表，按修改时间新→旧。 */
    @NonNull
    default List<File> listPendantMediaFiles() {
        return Collections.emptyList();
    }

    /** 清空落盘目录下所有文件，返回删除数量。 */
    default int clearPendantStorage() {
        return 0;
    }
}