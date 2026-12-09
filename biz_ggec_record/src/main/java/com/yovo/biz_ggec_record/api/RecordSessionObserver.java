package com.yovo.biz_ggec_record.api;

import androidx.annotation.NonNull;

import com.yovo.biz_ggec_record.model.RecordAvParams;
import com.yovo.biz_ggec_record.model.RecordAvStatus;
import com.yovo.biz_ggec_record.model.RecordDeviceInfo;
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

    /** WIFI CmdStatus（0）应答/上报。 */
    default void onWifiStatusUpdated(@NonNull RecordWifiStatus status) {
    }

    /**
     * 挂件 Opus 累计统计，用于和设备侧 bytes=/packets= 对比。
     *
     * @param opusBytes  已提取并写入的 Opus 总字节
     * @param frames     成功提取的帧数
     * @param dropped    无法取出 240 字节而丢弃的帧数
     * @param seqMissing 混流公共 seq 缺帧总数（Opus/JPEG 共用序号）
     * @param finished   true 表示本次开流已结束
     */
    default void onPendantOpusStats(long opusBytes, int frames, int dropped, int seqMissing,
                                    boolean finished) {
    }
}