package com.yovo.biz_ggec_record.api;

import androidx.annotation.NonNull;

import com.yovo.biz_ggec_record.model.RecordAvParams;
import com.yovo.biz_ggec_record.model.RecordAvStatus;
import com.yovo.biz_ggec_record.model.RecordDeviceInfo;
import com.yovo.biz_ggec_record.model.RecordDeviceRecordStatus;
import com.yovo.biz_ggec_record.model.RecordLinkStats;
import com.yovo.biz_ggec_record.model.RecordPreviewMode;
import com.yovo.biz_ggec_record.model.RecordWifiStatus;

/**
 * 音视频会话事件。主线程派发。
 */
public interface RecordSessionObserver {

    default void onLinkStats(@NonNull RecordLinkStats stats) {
    }

    default void onSessionError(@NonNull String message) {
    }

    /** @param path 绝对路径 */
    default void onRecordingStarted(@NonNull String path) {
    }

    /** @param path 绝对路径 */
    default void onRecordingFinished(@NonNull String path, long bytes, long durationMs) {
    }

    default void onRecordingFailed(@NonNull String message) {
    }

    default void onPreviewModeChanged(@NonNull RecordPreviewMode mode, @NonNull String rtspUrl) {
    }

    /** RTSP 已出首帧 / 进入可播放状态。 */
    default void onRtspPlaying() {
    }

    default void onDeviceInfoUpdated(@NonNull RecordDeviceInfo info) {
    }

    /** CAMERA CmdAVParams（11）应答/上报。 */
    default void onAvParamsUpdated(@NonNull RecordAvParams params) {
    }

    /** CAMERA CmdAVStatus（13）应答/上报。 */
    default void onAvStatusUpdated(@NonNull RecordAvStatus status) {
    }

    /** CAMERA CmdLiveStatus（14）应答/上报：直播状态（0=未录制，1=录制中）。 */
    default void onLiveStatusUpdated(int status) {
    }

    /** WIFI CmdStatus（0）应答/上报。 */
    default void onWifiStatusUpdated(@NonNull RecordWifiStatus status) {
    }

    /** CUSTOM CmdRecordStatus（2）应答/上报：设备端录音状态。 */
    default void onDeviceRecordStatusUpdated(@NonNull RecordDeviceRecordStatus status) {
    }

    /** CUSTOM CmdRecordStop（1）ACK：刚保存的设备录音文件信息。 */
    default void onDeviceRecordStopped(@NonNull String filename, double durationSec,
                                       @NonNull String url) {
    }

    /** CUSTOM CmdGetAudioCount（11）ACK：设备端录音数量。 */
    default void onDeviceRecordCountUpdated(int count) {
    }

    /** CUSTOM CmdAudioFileDelete（5）ACK：设备端录音文件已删除。 */
    default void onDeviceRecordDeleted(@NonNull String filename) {
    }

    /**
     * 挂件 Opus 累计统计，用于和设备侧 bytes=/packets= 对比。
     *
     * @param opusBytes  已提取并写入的 Opus 总字节
     * @param frames     成功提取的帧数
     * @param dropped    无法取出 Opus 数据而丢弃的帧数
     * @param seqMissing 音频 seq 缺帧总数（音频独立计数器，u8 回绕）
     * @param finished   true 表示本次开流已结束
     */
    default void onPendantOpusStats(long opusBytes, int frames, int dropped, int seqMissing,
                                    boolean finished) {
    }

    /** 挂件 JPEG 图片已落盘（AV 调试媒体网格实时刷新）。 */
    default void onPendantJpegSaved(@NonNull String absolutePath) {
    }

    /** AI CmdAiSessionOpen（0）：设备端请求打开 AI 会话。 */
    default void onAiSessionOpenRequested(int sessionId, int avType) {
    }

    /** AI CmdAiSessionStop（1）：设备端请求结束 AI 会话。 */
    default void onAiSessionStopRequested(int sessionId, int reason) {
    }

    /** AI CmdAiSessionStatus（3）：会话状态（0=无会话，1=会话中）。 */
    default void onAiSessionStatusUpdated(int status) {
    }

    /** AI CmdAiEnable（4）：AI 开关状态。 */
    default void onAiEnableUpdated(boolean enabled) {
    }

    /** AI 会话期间设备链路断开。 */
    default void onAiSessionDisconnected() {
    }
}