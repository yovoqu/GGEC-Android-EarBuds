package com.yovo.biz_agent.api;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.yovo.biz_agent.model.session.AgentDuplex;
import com.yovo.biz_agent.model.media.AudioOutputProfile;
import com.yovo.biz_agent.model.model.ModelRef;

import java.util.Objects;

/** 打开或附着一条实时流会话的纯抽象请求包（零硬件/UI 概念）。 */
public record RealtimeSessionRequest(
        @NonNull String agentId,
        @Nullable String reuseSessionId,
        @Nullable AudioInputStream audioInputStream,
        @Nullable VisualInputStream visualInputStream,
        @Nullable AudioOutputSink audioOutputSink,
        @NonNull AudioOutputProfile outputProfile,
        @NonNull AgentDuplex initialDuplex,
        @Nullable ModelRef modelOverride,
        boolean autoCloseAfterSingleTurn,
        boolean ambientBackgroundStream) {

    public RealtimeSessionRequest {
        Objects.requireNonNull(agentId, "agentId");
        Objects.requireNonNull(outputProfile, "outputProfile");
        Objects.requireNonNull(initialDuplex, "initialDuplex");
    }
}
