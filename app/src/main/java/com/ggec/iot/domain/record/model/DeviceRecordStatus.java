package com.ggec.iot.domain.record.model;

/**
 * 设备端录音状态（领域模型）。
 */
public final class DeviceRecordStatus {

    private final int status;
    private final double durationSec;
    private final String filename;

    public DeviceRecordStatus(int status, double durationSec, String filename) {
        this.status = status;
        this.durationSec = durationSec;
        this.filename = filename == null ? "" : filename;
    }

    public static DeviceRecordStatus empty() {
        return new DeviceRecordStatus(0, 0.0, "");
    }

    /** 0=未录音，1=录音中。 */
    public int status() {
        return status;
    }

    public double durationSec() {
        return durationSec;
    }

    public String filename() {
        return filename;
    }

    public boolean recording() {
        return status == 1;
    }
}
