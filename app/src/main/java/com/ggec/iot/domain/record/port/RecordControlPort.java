package com.ggec.iot.domain.record.port;

import com.ggec.iot.domain.record.model.PendantMediaItem;
import com.ggec.iot.domain.record.model.PendantPcmFile;
import com.ggec.iot.domain.record.model.RecordVideoCodec;

import java.util.List;

/**
 * Record 音视频会话控制端口（领域侧）。由 provider/biz_ggec_record 实现，装配根注入。
 *
 * <p>视频输出：Surface 是 Android 平台句柄，领域层不能引用 {@code android.*}，故此处以不透明
 * {@code Object} 承载，仅由 provider 在实现处向下转型为 {@link android.view.Surface}——这是
 * 明确声明的层边界转换，不是第二套模型。</p>
 */
public interface RecordControlPort {

    void connect(String macAddress, String deviceName);

    void disconnect();

    boolean isReady();

    void setMuted(boolean muted);

    void setVideoCodec(RecordVideoCodec codec);

    /** @param surface 不透明 Android Surface 句柄，传 null 表示停止视频输出。 */
    void setVideoSurface(Object surface);

    /**
     * 带窗口尺寸的 Surface 绑定（RTSP LibVLC 需要）。
     * 默认忽略尺寸并回落到 {@link #setVideoSurface(Object)}。
     */
    default void setVideoSurface(Object surface, int width, int height) {
        setVideoSurface(surface);
    }

    /** 设备链路预览：由设备下发的 RTSP 地址开预览。 */
    void startRtspPreview(String rtspUrl);

    /** 调试直连：跳过 BLE，直接用 RTSP URL 开预览。 */
    void previewRtsp(String url);

    /** 停止 RTSP 预览（只停画面，不断开 BLE 连接）。 */
    default void stopRtspPreview() {
    }

    void startRecording();

    void stopRecording();

    boolean isRecording();

    /** 查询 AI 音视频流参数（CAMERA CmdAVParams get）。 */
    default void refreshAvParams() {
    }

    /** 设置 AI 音视频流参数（CAMERA CmdAVParams set）。 */
    default void setAvParams(int audioRateKbps, double videoFps) {
    }

    /** 启动 AI 音视频流（CAMERA CmdAVStart）。 */
    default void startAvStream() {
    }

    /** 停止直播/录像/音视频流（CAMERA CmdStop）。 */
    default void stopAvStream() {
    }

    /** 查询 AI 音视频流状态（CAMERA CmdAVStatus）。 */
    default void refreshAvStatus() {
    }

    /** 开启直播模式（CAMERA CmdLive 4）。 */
    default void startLive() {
    }

    /** 停止直播/录像（CAMERA CmdStop 6）。 */
    default void stopLive() {
    }

    /** 查询直播状态（CAMERA CmdLiveStatus 14）。 */
    default void refreshLiveStatus() {
    }

    /**
     * 启动设备 WiFi STA 配网（WIFI CmdStart）。
     *
     * @param ssid     目标热点 SSID
     * @param password 热点密码（可为空）
     */
    default void wifiStaStart(String ssid, String password) {
    }

    /** 查询设备 WiFi 状态（WIFI CmdStatus）。 */
    default void refreshWifiStatus() {
    }

    /** 仅断开设备 WiFi（WIFI CmdStop）。 */
    default void wifiStaStop() {
    }

    /** 关闭设备 http server 并断开 WiFi（WIFI CmdHttpStop）。 */
    default void wifiHttpStop() {
    }

    /** 设备端开始录音（CUSTOM CmdRecordStart）。 */
    default void recordStart() {
    }

    /** 设备端停止录音（CUSTOM CmdRecordStop）。 */
    default void recordStop() {
    }

    /** 查询设备端录音状态（CUSTOM CmdRecordStatus）。 */
    default void refreshRecordStatus() {
    }

    /** 查询设备端录音数量（CUSTOM CmdGetAudioCount）。 */
    default void refreshRecordCount() {
    }

    /** 删除设备端录音文件（CUSTOM CmdAudioFileDelete）。 */
    default void deleteRecordFile(String filename) {
    }

    /** 最近一次 WIFI CmdStatus 上报的设备 ip；未知返回 null。 */
    @androidx.annotation.Nullable
    default String wifiStatusIp() {
        return null;
    }

    /** 调试：连接后手动请求 MTU（ATT Exchange MTU）。 */
    default void requestMtu(int mtu) {
    }

    /** 开始 OTA（OTA CmdStart）。 */
    default void otaStart() {
    }

    /** 开始 OTA，指定类型：0=镜像(系统)升级，1=应用升级。 */
    default void otaStart(int mode) {
    }

    /** 结束 OTA（OTA CmdStop）。 */
    default void otaStop() {
    }

    /** 启动设备 WiFi http 服务（WIFI CmdHttpStart），用于“应用升级”前置。 */
    default void wifiHttpStart(String ssid, String password) {
    }

    /**
     * 下载设备会议录音（调试）：经 CmdHttpStart(STA ssid/password) 启动设备 WiFi + http server，
     * 拿到 ip 后拉取 {@code .media_manifest.json} 并逐个下载 audios。进度经 {@link RecordObserver} 下载事件回调。
     *
     * @param ssid      热点 SSID
     * @param password  热点密码（可为空）
     * @param targetDir 下载目录绝对路径；为空使用应用私有目录
     */
    default void startMediaDownload(String ssid, String password, String targetDir) {
    }

    /** 取消正在进行的录音下载。 */
    default void cancelMediaDownload() {
    }

    /**
     * 调试：向设备 RX/协议写特征直接写入原始字节（不封装 BF 帧）。
     * 未就绪时忽略。
     */
    default void sendRawBytes(byte[] payload) {
    }

    /** 挂件 PCM 落盘目录绝对路径。 */
    default String pendantStorageDirectory() {
        return "";
    }

    /** 落盘目录下 PCM 列表（新→旧）。 */
    default List<PendantPcmFile> listPendantPcmFiles() {
        return List.of();
    }

    /** AV 调试媒体（图片+音频）列表（新→旧）。 */
    default List<PendantMediaItem> listPendantMediaItems() {
        return List.of();
    }

    /** 开启或关闭开发者调试落盘模式（默认关闭：常规 AI 伴随与对话仅走纯内存流式）。 */
    default void setDebugFileCaptureEnabled(boolean enabled) {
    }

    /** 清空挂件落盘目录下所有文件，返回删除数量。 */
    default int clearPendantStorage() {
        return 0;
    }

    void setObserver(RecordObserver observer);

    void close();
}