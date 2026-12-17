package com.ggec.iot.domain.record.port;

import com.ggec.iot.domain.record.model.DeviceRecordStatus;
import com.ggec.iot.domain.record.model.RecordAvParams;
import com.ggec.iot.domain.record.model.RecordAvStatus;
import com.ggec.iot.domain.record.model.RecordConnectionState;
import com.ggec.iot.domain.record.model.RecordLinkStats;
import com.ggec.iot.domain.record.model.RecordPreviewMode;
import com.ggec.iot.domain.record.model.RecordWifiStatus;

/**
 * Record 会话事件（领域侧观察者）。与 biz 两组 observer 由 provider 归并为单一回调面。
 */
public interface RecordObserver {

    default void onConnectionStateChanged(RecordConnectionState state) {
    }

    default void onConnectionFailed(String message) {
    }

    default void onLinkStats(RecordLinkStats stats) {
    }

    default void onSessionError(String message) {
    }

    default void onRecordingStarted(String path) {
    }

    default void onRecordingFinished(String path, long bytes, long durationMs) {
    }

    default void onRecordingFailed(String message) {
    }

    default void onPreviewModeChanged(RecordPreviewMode mode, String rtspUrl) {
    }

    /** RTSP 已出首帧 / 进入可播放状态。 */
    default void onRtspPlaying() {
    }

    default void onAvParamsUpdated(RecordAvParams params) {
    }

    default void onAvStatusUpdated(RecordAvStatus status) {
    }

    /** CAMERA CmdLiveStatus（14）：直播状态 0=未录制（停止），1=录制中。 */
    default void onLiveStatusUpdated(int status) {
    }

    /** WIFI CmdStatus 应答/上报。 */
    default void onWifiStatusUpdated(RecordWifiStatus status) {
    }

    /** 设备端录音状态（CUSTOM CmdRecordStatus）。 */
    default void onDeviceRecordStatusUpdated(DeviceRecordStatus status) {
    }

    /** 设备端停止录音并保存的文件信息（CUSTOM CmdRecordStop ACK）。 */
    default void onDeviceRecordStopped(String filename, double durationSec, String url) {
    }

    /** 设备端录音数量（CUSTOM CmdGetAudioCount）。 */
    default void onDeviceRecordCountUpdated(int count) {
    }

    /** 设备端录音文件已删除（CUSTOM CmdAudioFileDelete ACK）。 */
    default void onDeviceRecordDeleted(String filename) {
    }

    /**
     * 挂件 Opus 累计统计，字段与设备侧 bytes=/packets= 对齐。
     * seqMissing 为混流公共 seq 缺帧总数。
     *
     * @param finished true 表示本次开流结束
     */
    default void onPendantOpusStats(long opusBytes, int frames, int dropped, int seqMissing,
                                    boolean finished) {
    }

    /** 挂件 JPEG 图片已落盘（AV 调试媒体网格实时刷新）。 */
    default void onPendantJpegSaved(String absolutePath) {
    }

    // ---- 录音下载（.media_manifest.json → audios）事件 ----

    default void onDownloadStarted() {
    }

    /** 清单解析完成。@param audioCount audios 条目数 */
    default void onDownloadManifestLoaded(int audioCount) {
    }

    default void onDownloadFileStarted(int index, int total, String fileName) {
    }

    /** @param totalBytes 未知时为 -1 */
    default void onDownloadFileProgress(int index, int total, String fileName,
                                        long downloadedBytes, long totalBytes) {
    }

    /** @param path 落盘文件绝对路径 */
    default void onDownloadFileSuccess(int index, int total, String fileName, String path, long bytes) {
    }

    default void onDownloadFileFailed(int index, int total, String fileName, String reason) {
    }

    default void onDownloadFinished(int successCount, int failedCount) {
    }

    default void onDownloadError(String message) {
    }
}