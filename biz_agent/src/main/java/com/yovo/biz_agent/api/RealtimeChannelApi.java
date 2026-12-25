package com.yovo.biz_agent.api;

import androidx.annotation.NonNull;

import com.yovo.biz_agent.model.session.HandoffOptions;

/**
 * 实时双向音视频多模态通道控制面（职责单一，严格隔离文本/工作流/配置）。
 */
public interface RealtimeChannelApi {

    @NonNull
    String open(@NonNull RealtimeSessionRequest request);

    void sendSignal(@NonNull String sessionId, @NonNull SessionSignal signal);

    void handoff(@NonNull String sessionId, @NonNull String targetAgentId, @NonNull HandoffOptions options);

    void close(@NonNull String sessionId);
}
