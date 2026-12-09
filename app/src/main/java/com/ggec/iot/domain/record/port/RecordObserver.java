package com.ggec.iot.domain.record.port;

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

    /** WIFI CmdStatus 应答/上报。 */
    default void onWifiStatusUpdated(RecordWifiStatus status) {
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
}