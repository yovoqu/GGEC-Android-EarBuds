package com.yovo.biz_agent.api;

import androidx.annotation.NonNull;

import com.yovo.biz_agent.model.session.AgentError;
import com.yovo.biz_agent.model.media.AudioStreamDescriptor;

/** 纯抽象上行音频流端口（彻底隔离麦克风/外设/文件/网络流来源）。 */
public interface AudioInputStream {

    @NonNull
    AudioStreamDescriptor descriptor();

    @NonNull
    AgentSubscription open(@NonNull AudioFrameConsumer consumer);

    interface AudioFrameConsumer {
        void onPcm16(@NonNull byte[] pcm16, int sampleRateHz, long timestampMs);

        void onError(@NonNull AgentError error);
    }
}
