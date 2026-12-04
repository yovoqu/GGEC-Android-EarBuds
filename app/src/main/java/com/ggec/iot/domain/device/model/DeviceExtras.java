package com.ggec.iot.domain.device.model;

import java.util.Objects;

/**
 * 收敛的设备扩展事实（序列号、细粒度版本号、存储空间、温度状态）。
 * 缺失字段一律以空串或 {@link #UNKNOWN_INT} / {@link #UNKNOWN_LONG} 显式表达。
 */
public record DeviceExtras(
        String serialNumber,
        int buildNo,
        String ispVersion,
        int ispBuildNo,
        String emmcFirmware,
        long storageTotalMb,
        long storageUsedMb,
        long storageFreeMb,
        int temperatureStatus
) {

    public static final int UNKNOWN_INT = -1;
    public static final long UNKNOWN_LONG = -1L;
    public static final int TEMP_NORMAL = 0;
    public static final int TEMP_OVERHEAT = 1;

    public DeviceExtras {
        Objects.requireNonNull(serialNumber, "serialNumber");
        Objects.requireNonNull(ispVersion, "ispVersion");
        Objects.requireNonNull(emmcFirmware, "emmcFirmware");
    }

    public static DeviceExtras empty() {
        return new DeviceExtras("", UNKNOWN_INT, "", UNKNOWN_INT, "",
                UNKNOWN_LONG, UNKNOWN_LONG, UNKNOWN_LONG, UNKNOWN_INT);
    }

    public boolean hasStorage() {
        return storageTotalMb > 0L;
    }

    public boolean hasTemperature() {
        return temperatureStatus >= 0;
    }
}
