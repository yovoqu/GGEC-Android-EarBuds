package com.yovo.biz_ggec_record.model;

import androidx.annotation.NonNull;

/**
 * 设备端录音状态（CUSTOM CmdRecordStatus 快照）。
 */
public final class RecordDeviceRecordStatus {

    private final int status;
    private final double durationSec;
    private final String filename;

    public RecordDeviceRecordStatus(int status, double durationSec, @NonNull String filename) {
        this.status = status;
        this.durationSec = durationSec;
        this.filename = filename == null ? "" : filename;
    }

    @NonNull
    public static RecordDeviceRecordStatus empty() {
        return new RecordDeviceRecordStatus(0, 0.0, "");
    }

    /** 0=未录音，1=录音中。 */
    public int status() {
        return status;
    }

    public double durationSec() {
        return durationSec;
    }

    @NonNull
    public String filename() {
        return filename;
    }

    public boolean recording() {
        return status == 1;
    }
}
