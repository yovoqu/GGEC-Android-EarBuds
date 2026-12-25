package com.yovo.biz_agent.api;

import androidx.annotation.NonNull;

/** 纯抽象事件驱动视觉帧流端口（不做帧率假设，支持任意图像源）。 */
public interface VisualInputStream {

    @NonNull
    String streamId();

    @NonNull
    AgentSubscription open(@NonNull VisualFrameConsumer consumer);

    interface VisualFrameConsumer {
        void onImageFrame(@NonNull byte[] data, @NonNull String mimeType, long timestampMs);
    }
}
