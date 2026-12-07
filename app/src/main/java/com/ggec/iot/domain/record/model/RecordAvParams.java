package com.ggec.iot.domain.record.model;

/**
 * CAMERA CmdAVParams（11）快照。
 */
public final class RecordAvParams {

    public static final int UNKNOWN = -1;

    private final int audioRate;
    private final double videoFps;

    public RecordAvParams(int audioRate, double videoFps) {
        this.audioRate = audioRate;
        this.videoFps = videoFps;
    }

    public static RecordAvParams empty() {
        return new RecordAvParams(UNKNOWN, 0.0);
    }

    public int audioRate() {
        return audioRate;
    }

    public double videoFps() {
        return videoFps;
    }
}
