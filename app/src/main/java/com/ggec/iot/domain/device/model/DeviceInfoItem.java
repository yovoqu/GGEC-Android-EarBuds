package com.ggec.iot.domain.device.model;

import java.util.Objects;

/**
 * 抽象的设备信息 / 版本条目。
 *
 * <p>具体需要展示哪些项、顺序、名称（{@code label}）与取值（{@code value}）全部由各 Biz 侧决定；
 * 未获取到时 {@code value} 为空串，APP 侧统一以 {@code "--"} 占位展示。</p>
 */
public record DeviceInfoItem(String key, String label, String value) {

    public DeviceInfoItem {
        Objects.requireNonNull(key, "key");
        Objects.requireNonNull(label, "label");
        Objects.requireNonNull(value, "value");
    }
}
