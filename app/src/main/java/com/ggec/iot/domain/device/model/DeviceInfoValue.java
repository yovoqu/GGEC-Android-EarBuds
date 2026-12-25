package com.ggec.iot.domain.device.model;

import java.util.Objects;

/**
 * 设备信息/版本条目的强类型原始值（不含任何 UI 格式化文案）。
 * 缺失或未知由显式语义表达，界面层统一格式化并在缺失时渲染为 {@code "--"}。
 */
public sealed interface DeviceInfoValue {

    /** 文本类事实值（版本号、序列号、颜色编号等）；空串表示未上报。 */
    record Text(String value) implements DeviceInfoValue {
        public Text {
            Objects.requireNonNull(value, "value");
        }

        @Override
        public boolean isPresent() {
            return !value.isBlank();
        }
    }

    /** 存储容量事实值（单位 MiB）；{@code totalMb <= 0} 表示未上报。 */
    record Storage(long usedMb, long totalMb, long freeMb) implements DeviceInfoValue {
        @Override
        public boolean isPresent() {
            return totalMb > 0L;
        }
    }

    boolean isPresent();
}
