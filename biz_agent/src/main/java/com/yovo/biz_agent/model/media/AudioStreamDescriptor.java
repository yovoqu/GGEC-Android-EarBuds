package com.yovo.biz_agent.model.media;

import androidx.annotation.NonNull;

import java.util.Objects;

/** 纯音频流元数据：以正交布尔标志显式描述本地采集、端侧 VAD、硬件 AEC 与物理门控能力。 */
public record AudioStreamDescriptor(
        @NonNull String streamId,
        int sampleRateHz,
        int channelCount,
        boolean isLocalMicrophone,
        boolean vadEmbedded,
        boolean aecProvided,
        boolean hardwareGated) {

    public AudioStreamDescriptor {
        Objects.requireNonNull(streamId, "streamId");
        if (sampleRateHz <= 0) {
            throw new IllegalArgumentException("sampleRateHz must be > 0");
        }
        if (channelCount <= 0) {
            throw new IllegalArgumentException("channelCount must be > 0");
        }
    }
}
