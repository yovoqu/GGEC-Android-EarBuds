package com.ggec.iot.domain.device.model;

/** 电量快照。-1 表示未知（界面显示 --）。 */
public record BatterySnapshot(int left, int right, int caseLevel, boolean caseCharging,
                              int deviceLevel, boolean deviceCharging) {

    public static final int UNKNOWN = -1;

    public BatterySnapshot(int left, int right, int caseLevel, boolean caseCharging) {
        this(left, right, caseLevel, caseCharging, UNKNOWN, false);
    }

    public static BatterySnapshot unknown() {
        return new BatterySnapshot(UNKNOWN, UNKNOWN, UNKNOWN, false, UNKNOWN, false);
    }

    public static BatterySnapshot wholeDevice(int level, boolean charging) {
        return new BatterySnapshot(UNKNOWN, UNKNOWN, UNKNOWN, false, level, charging);
    }

    public boolean hasLeft() {
        return left >= 0;
    }

    public boolean hasRight() {
        return right >= 0;
    }

    public boolean hasCase() {
        return caseLevel >= 0;
    }

    public boolean hasDevice() {
        return deviceLevel >= 0;
    }
}
