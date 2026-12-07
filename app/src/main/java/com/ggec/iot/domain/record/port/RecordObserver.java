package com.ggec.iot.domain.record.port;

import com.ggec.iot.domain.record.model.RecordAvParams;
import com.ggec.iot.domain.record.model.RecordAvStatus;
import com.ggec.iot.domain.record.model.RecordConnectionState;
import com.ggec.iot.domain.record.model.RecordLinkStats;
import com.ggec.iot.domain.record.model.RecordPreviewMode;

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
}