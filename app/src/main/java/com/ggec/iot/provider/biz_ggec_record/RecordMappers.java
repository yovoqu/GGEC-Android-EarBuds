package com.ggec.iot.provider.biz_ggec_record;

import com.ggec.iot.domain.record.model.RecordAvParams;
import com.ggec.iot.domain.record.model.RecordAvStatus;
import com.ggec.iot.domain.record.model.RecordConnectionState;
import com.ggec.iot.domain.record.model.RecordLinkStats;
import com.ggec.iot.domain.record.model.RecordNearbyDevice;
import com.ggec.iot.domain.record.model.RecordPreviewMode;
import com.ggec.iot.domain.record.model.RecordScanFailure;
import com.ggec.iot.domain.record.model.RecordVideoCodec;
import com.ggec.iot.domain.record.model.RecordWifiStatus;

/**
 * biz_ggec_record 类型 ↔ app 领域类型的唯一翻译点。映射穷尽、无 default 兜底。
 */
public final class RecordMappers {

    private RecordMappers() {
    }

    public static RecordConnectionState state(
            com.yovo.biz_ggec_record.model.RecordConnectionState state) {
        return switch (state) {
            case IDLE -> RecordConnectionState.IDLE;
            case CONNECTING -> RecordConnectionState.CONNECTING;
            case CONNECTED -> RecordConnectionState.CONNECTED;
            case READY -> RecordConnectionState.READY;
            case DISCONNECTED -> RecordConnectionState.DISCONNECTED;
        };
    }

    public static com.yovo.biz_ggec_record.model.RecordVideoCodec codec(RecordVideoCodec codec) {
        return switch (codec) {
            case H264 -> com.yovo.biz_ggec_record.model.RecordVideoCodec.H264;
            case H265 -> com.yovo.biz_ggec_record.model.RecordVideoCodec.H265;
        };
    }

    public static RecordScanFailure failure(
            com.yovo.biz_ggec_record.model.RecordScanFailure failure) {
        return switch (failure) {
            case BLUETOOTH_DISABLED -> RecordScanFailure.BLUETOOTH_DISABLED;
            case PERMISSION_DENIED -> RecordScanFailure.PERMISSION_DENIED;
            case BLE_UNSUPPORTED -> RecordScanFailure.BLE_UNSUPPORTED;
            case THROTTLED -> RecordScanFailure.THROTTLED;
            case FAILED -> RecordScanFailure.FAILED;
        };
    }

    public static RecordLinkStats stats(com.yovo.biz_ggec_record.model.RecordLinkStats stats) {
        return new RecordLinkStats(stats.videoKbps(), stats.audioKbps(), stats.videoFps());
    }

    public static RecordNearbyDevice device(
            com.yovo.biz_ggec_record.model.RecordNearbyDevice device) {
        return new RecordNearbyDevice(device.macAddress(), device.name(), device.rssi());
    }

    public static RecordPreviewMode previewMode(
            com.yovo.biz_ggec_record.model.RecordPreviewMode mode) {
        return switch (mode) {
            case BLE_AV -> RecordPreviewMode.BLE_AV;
            case RTSP -> RecordPreviewMode.RTSP;
        };
    }

    public static RecordAvParams avParams(
            com.yovo.biz_ggec_record.model.RecordAvParams params) {
        return new RecordAvParams(params.audioRate(), params.videoFps());
    }

    public static RecordAvStatus avStatus(
            com.yovo.biz_ggec_record.model.RecordAvStatus status) {
        return new RecordAvStatus(status.status(), status.avType(), status.duration());
    }

    public static RecordWifiStatus wifiStatus(
            com.yovo.biz_ggec_record.model.RecordWifiStatus status) {
        return new RecordWifiStatus(
                status.mode(),
                status.status(),
                status.cause(),
                status.httpd(),
                status.ssid(),
                status.passwd(),
                status.ip());
    }
}