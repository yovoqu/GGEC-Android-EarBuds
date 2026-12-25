package com.ggec.iot.ui.device;

import com.ggec.iot.domain.device.model.BatterySnapshot;
import com.ggec.iot.domain.device.model.CapabilityOption;
import com.ggec.iot.domain.device.model.ConnectionState;
import com.ggec.iot.domain.device.model.ControlRange;
import com.ggec.iot.domain.device.model.ControlValue;
import com.ggec.iot.domain.device.model.DeviceCapabilityGroup;
import com.ggec.iot.domain.device.model.DeviceCapabilityKind;
import com.ggec.iot.domain.device.model.DeviceCapabilityView;
import com.ggec.iot.domain.device.model.DeviceFacts;
import com.ggec.iot.domain.device.model.DeviceId;
import com.ggec.iot.domain.device.model.DeviceIdentity;
import com.ggec.iot.domain.device.model.DeviceInfoSnapshot;
import com.ggec.iot.domain.device.model.DeviceLiveState;
import com.ggec.iot.domain.device.model.DeviceProfileView;
import com.ggec.iot.domain.device.model.DeviceRecord;
import com.ggec.iot.domain.device.model.DeviceState;
import com.ggec.iot.domain.device.model.DeviceInfoItem;
import com.ggec.iot.domain.device.model.DeviceInfoKey;
import com.ggec.iot.domain.device.model.DualConnectionView;
import com.ggec.iot.domain.device.model.RecordFileView;
import com.ggec.iot.domain.device.model.RecordOrigin;
import com.ggec.iot.domain.device.model.SyncPhase;
import com.ggec.iot.domain.device.model.WearState;

import java.util.List;
import java.util.Map;
import java.util.Optional;

/** 界面测试用来声明能力描述和设备信息快照。数据是测试输入，不是一套模拟设备。 */
public final class DeviceProfileFixtures {

    private DeviceProfileFixtures() {
    }

    public static DeviceCapabilityView capability(String id, String title,
                                                  DeviceCapabilityGroup group,
                                                  DeviceCapabilityKind kind,
                                                  CapabilityOption... options) {
        return new DeviceCapabilityView(id, title, group, kind, List.of(options),
                Optional.empty());
    }

    public static DeviceCapabilityView level(String id, String title, DeviceCapabilityGroup group,
                                             Integer min, Integer max, Integer step) {
        Optional<ControlRange> range = min == null
                ? Optional.empty()
                : Optional.of(ControlRange.of(min, max, step));
        return new DeviceCapabilityView(id, title, group, DeviceCapabilityKind.LEVEL,
                List.of(), range);
    }

    public static CapabilityOption option(String id, String title) {
        return new CapabilityOption(id, title);
    }

    public static DeviceProfileView profile(String modelId, String displayName,
                                            DeviceCapabilityView... capabilities) {
        return new DeviceProfileView(modelId, displayName, List.of(capabilities));
    }

    public static DeviceState state(Map<String, ControlValue> values) {
        return new DeviceState(values);
    }

    public static DeviceState state(String capabilityId, ControlValue value) {
        return new DeviceState(Map.of(capabilityId, value));
    }

    public static DeviceInfoSnapshot ready(String modelId, DeviceState state) {
        return snapshot(ConnectionState.READY, modelId, WearState.NOT_WORN, state,
                Optional.empty(), List.of());
    }

    public static DeviceInfoSnapshot ready(String modelId, DeviceState state,
                                           Optional<DualConnectionView> dualConnection,
                                           List<RecordFileView> recordFiles) {
        return snapshot(ConnectionState.READY, modelId, WearState.NOT_WORN, state,
                dualConnection, recordFiles);
    }

    public static DeviceInfoSnapshot connecting(String modelId) {
        DeviceId id = new DeviceId(modelId, "AA:BB:CC:00:00:09");
        DeviceRecord record = new DeviceRecord(id, new DeviceIdentity("", "", ""), "", 0L);
        return new DeviceInfoSnapshot(id, record, null, RecordOrigin.ARCHIVED,
                DeviceLiveState.empty(ConnectionState.CONNECTING));
    }

    public static DeviceInfoSnapshot idle() {
        return null;
    }

    private static DeviceInfoSnapshot snapshot(ConnectionState connection, String modelId,
                                               WearState wearState, DeviceState state,
                                               Optional<DualConnectionView> dualConnection,
                                               List<RecordFileView> recordFiles) {
        DeviceId id = new DeviceId(modelId, "AA:BB:CC:00:00:04");
        DeviceRecord record = new DeviceRecord(id,
                new DeviceIdentity(modelId + "-display", "", ""), "", 0L);
        DeviceFacts facts = new DeviceFacts(
                new BatterySnapshot(80, 70, -1, true),
                wearState,
                DeviceFacts.UNKNOWN_INT,
                List.of(DeviceInfoItem.text(DeviceInfoKey.EAR_COLOR, "3")),
                List.of(DeviceInfoItem.text(DeviceInfoKey.FIRMWARE, "1.2.0.5")));
        DeviceLiveState live = new DeviceLiveState(
                connection,
                connection == ConnectionState.READY ? SyncPhase.SYNCED : SyncPhase.IDLE,
                facts,
                state,
                dualConnection,
                recordFiles);
        return new DeviceInfoSnapshot(
                id,
                record,
                null,
                connection == ConnectionState.READY ? RecordOrigin.LIVE : RecordOrigin.ARCHIVED,
                live);
    }
}
