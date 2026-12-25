package com.yovo.biz_agent.model.media;

import androidx.annotation.NonNull;

import java.util.Objects;

/** 纯音频流元数据：是否已内建 VAD 是流的固有属性，彻底解耦具体设备或采集源。 */
public record AudioStreamDescriptor(
        @NonNull String streamId,
        int sampleRateHz,
        int channelCount,
        boolean vadEmbedded) {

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
