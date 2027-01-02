package com.yovo.biz_ggec_record.model;

/**
 * CAMERA CmdAVStatus（13）快照：AI 音视频流状态。
 */
public final class RecordAvStatus {

    public static final int UNKNOWN = -1;

    private final int status;
    private final int avType;
    private final int duration;

    public RecordAvStatus(int status, int avType, int duration) {
        this.status = status;
        this.avType = avType;
        this.duration = duration;
    }

    public static RecordAvStatus empty() {
        return new RecordAvStatus(UNKNOWN, UNKNOWN, UNKNOWN);
    }

    public int status() {
        return status;
    }

    public int avType() {
        return avType;
    }

    public int duration() {
        return duration;
    }

    /** 是否处于活跃 AV 流状态（1=启动中/运行中，2=已运行）。 */
    public boolean isActive() {
        return status == 1 || status == 2;
    }
}
