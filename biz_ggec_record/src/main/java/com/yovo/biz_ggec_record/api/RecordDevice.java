package com.yovo.biz_ggec_record.api;

import androidx.annotation.NonNull;

import com.yovo.biz_ggec_record.model.RecordAvStatus;
import com.yovo.biz_ggec_record.model.RecordDeviceInfo;
import com.yovo.biz_ggec_record.model.RecordDeviceRecordStatus;
import com.yovo.biz_ggec_record.model.RecordWifiStatus;

import java.util.List;
import java.util.Objects;

/**
 * Record 设备产品目录、能力定义与统一状态快照契约（对齐 HS/WY Biz 规范）。
 */
public final class RecordDevice {

    private RecordDevice() {
    }

    public enum Capability {
        AI_CHAT,
        RTSP_PREVIEW,
        AV_PROTOCOL_DEBUG,
        WIFI_PROVISION,
        HALL_DETECTION,
        TOUCH_DETECTION,
        FACTORY_RESET,
        BLUETOOTH_NAME
    }

    public enum Group {
        AI,
        RECORD,
        CONTROL,
        WEAR,
        ABOUT
    }

    public enum Form {
        TOGGLE,
        ACTION,
        GATE
    }

    public record Feature(@NonNull Capability capability,
                          @NonNull Group group,
                          @NonNull Form form) {
        public Feature {
            Objects.requireNonNull(capability, "capability");
            Objects.requireNonNull(group, "group");
            Objects.requireNonNull(form, "form");
        }
    }

    public record Product(@NonNull String modelId,
                          @NonNull String displayName,
                          @NonNull List<Feature> features) {
        public Product {
            Objects.requireNonNull(modelId, "modelId");
            Objects.requireNonNull(displayName, "displayName");
            features = List.copyOf(Objects.requireNonNull(features, "features"));
        }
    }

    public record Radios(@NonNull String bleAddress, @NonNull String bleName) {
        public Radios {
            bleAddress = bleAddress == null ? "" : bleAddress;
            bleName = bleName == null ? "" : bleName;
        }

        @NonNull
        public static Radios none() {
            return new Radios("", "");
        }
    }

    public record Snapshot(@NonNull RecordControl.State connection,
                           @NonNull RecordDeviceInfo deviceInfo,
                           @NonNull RecordAvStatus avStatus,
                           @NonNull RecordWifiStatus wifiStatus,
                           @NonNull RecordDeviceRecordStatus recordStatus) {
        public Snapshot {
            Objects.requireNonNull(connection, "connection");
            Objects.requireNonNull(deviceInfo, "deviceInfo");
            Objects.requireNonNull(avStatus, "avStatus");
            Objects.requireNonNull(wifiStatus, "wifiStatus");
            Objects.requireNonNull(recordStatus, "recordStatus");
        }

        @NonNull
        public static Snapshot empty(@NonNull RecordControl.State connection) {
            return new Snapshot(
                    connection,
                    RecordDeviceInfo.empty(),
                    RecordAvStatus.empty(),
                    RecordWifiStatus.empty(),
                    new RecordDeviceRecordStatus(0, 0L, ""));
        }
    }
}
