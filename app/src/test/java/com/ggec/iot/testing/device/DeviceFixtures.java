package com.ggec.iot.testing.device;

import com.ggec.iot.domain.device.model.BatterySnapshot;
import com.ggec.iot.domain.device.model.ConnectionState;
import com.ggec.iot.domain.device.model.ControlValue;
import com.ggec.iot.domain.device.model.DeviceFacts;
import com.ggec.iot.domain.device.model.DeviceId;
import com.ggec.iot.domain.device.model.DeviceIdentity;
import com.ggec.iot.domain.device.model.DeviceSnapshot;
import com.ggec.iot.domain.device.model.DeviceState;
import com.ggec.iot.domain.device.model.DeviceTarget;
import com.ggec.iot.domain.device.model.DeviceInfoItem;
import com.ggec.iot.domain.device.model.DeviceInfoKey;
import com.ggec.iot.domain.device.model.WearState;

import java.util.List;
import java.util.Map;
import java.util.Optional;

/** 设备域测试共用的快照/目标构造。 */
public final class DeviceFixtures {

    public static final DeviceId ID = new DeviceId("HS01", "AA:BB:CC:DD:EE:FF");

    private DeviceFixtures() {
    }

    public static DeviceTarget target() {
        return new DeviceTarget(ID, new DeviceIdentity("HS01", "11:22:33:44:55:66", "HS01"));
    }

    public static DeviceTarget targetWithoutClassic() {
        return new DeviceTarget(ID, new DeviceIdentity("HS01", "", ""));
    }

    public static DeviceSnapshot ready(String firmware, int leftBattery) {
        return snapshot(ConnectionState.READY, firmware, leftBattery, new DeviceState(
                Map.of("EQ_MODE", new ControlValue.Choice("POP"))));
    }

    public static DeviceSnapshot connecting() {
        return snapshot(ConnectionState.CONNECTING, "", BatterySnapshot.UNKNOWN, new DeviceState(Map.of()));
    }

    public static DeviceSnapshot disconnected() {
        return snapshot(ConnectionState.DISCONNECTED, "", BatterySnapshot.UNKNOWN, new DeviceState(Map.of()));
    }

    private static DeviceSnapshot snapshot(ConnectionState connection, String firmware,
                                           int leftBattery, DeviceState state) {
        List<DeviceInfoItem> versions = firmware.isEmpty()
                ? List.of()
                : List.of(DeviceInfoItem.text(DeviceInfoKey.FIRMWARE, firmware));
        DeviceFacts facts = new DeviceFacts(
                new BatterySnapshot(leftBattery, leftBattery, BatterySnapshot.UNKNOWN, false),
                WearState.UNKNOWN,
                DeviceFacts.UNKNOWN_INT,
                List.of(DeviceInfoItem.text(DeviceInfoKey.EAR_COLOR, "3")),
                versions);
        return new DeviceSnapshot(connection, ID.modelId(), facts,
                ID.address(), "HS01", "11:22:33:44:55:66", "HS01",
                state, Optional.empty(), List.of());
    }
}
