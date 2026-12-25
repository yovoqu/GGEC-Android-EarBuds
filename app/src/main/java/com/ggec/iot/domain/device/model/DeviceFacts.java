package com.ggec.iot.domain.device.model;

import java.util.List;
import java.util.Objects;

/**
 * 统一只读设备事实（全链路唯一事实载体，不包含任何特定协议字段与 UI 文案）。
 *
 * <ul>
 *   <li>跨机型实时遥测：{@code battery}（电量）、{@code wearState}（佩戴）、{@code temperatureStatus}（温度状态）。</li>
 *   <li>Biz 声明的抽象关于信息：{@code attributes}（设备属性列表）、{@code versions}（版本信息列表）。</li>
 * </ul>
 */
public record DeviceFacts(
        BatterySnapshot battery,
        WearState wearState,
        int temperatureStatus,
        List<DeviceInfoItem> attributes,
        List<DeviceInfoItem> versions
) {

    public static final int UNKNOWN_INT = -1;
    public static final int TEMP_NORMAL = 0;
    public static final int TEMP_OVERHEAT = 1;

    public DeviceFacts {
        Objects.requireNonNull(battery, "battery");
        Objects.requireNonNull(wearState, "wearState");
        attributes = List.copyOf(Objects.requireNonNull(attributes, "attributes"));
        versions = List.copyOf(Objects.requireNonNull(versions, "versions"));
    }

    public static DeviceFacts unknown() {
        return new DeviceFacts(
                BatterySnapshot.unknown(),
                WearState.UNKNOWN,
                UNKNOWN_INT,
                List.of(),
                List.of());
    }

    public boolean hasTemperature() {
        return temperatureStatus >= 0;
    }

    /** 有没有任何已上报的设备事实（电量或有效属性/版本值）。 */
    public boolean known() {
        if (battery.hasLeft() || battery.hasRight() || battery.hasCase() || battery.hasDevice()) {
            return true;
        }
        for (DeviceInfoItem item : versions) {
            if (item.value().isPresent()) {
                return true;
            }
        }
        for (DeviceInfoItem item : attributes) {
            if (item.value().isPresent()) {
                return true;
            }
        }
        return false;
    }
}
