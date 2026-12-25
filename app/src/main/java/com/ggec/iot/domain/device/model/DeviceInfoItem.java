package com.ggec.iot.domain.device.model;

import java.util.Objects;

/**
 * 抽象的设备信息 / 版本条目（语义键 + 强类型原始值）。
 *
 * <p>展示哪些条目与顺序由各 Biz 侧决定；文案与格式化统一由 APP UI 层负责。</p>
 */
public record DeviceInfoItem(DeviceInfoKey key, DeviceInfoValue value) {

    public DeviceInfoItem {
        Objects.requireNonNull(key, "key");
        Objects.requireNonNull(value, "value");
    }

    public static DeviceInfoItem text(DeviceInfoKey key, String value) {
        return new DeviceInfoItem(key, new DeviceInfoValue.Text(value));
    }

    public static DeviceInfoItem storage(DeviceInfoKey key, long usedMb, long totalMb, long freeMb) {
        return new DeviceInfoItem(key, new DeviceInfoValue.Storage(usedMb, totalMb, freeMb));
    }
}
