package com.yovo.biz_agent.api;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.yovo.biz_agent.model.media.AudioOutputProfile;
import com.yovo.biz_agent.model.model.ModelRef;
import com.yovo.biz_agent.model.session.AgentTurnPolicy;
import com.yovo.biz_agent.model.session.RealtimeSessionMode;

import java.util.List;
import java.util.Objects;

/**
 * 打开或附着一条实时多模态流会话的纯抽象请求包（零硬件/UI/视觉硬编码）：
 * PCM16 低延迟音频走 {@link #audioInputStream}，图像/视频/文档/遥测等所有其他感知源统一走 {@link #mediaSources}。
 */
public record RealtimeSessionRequest(
        @NonNull String agentId,
        @Nullable String reuseSessionId,
        @Nullable AudioInputStream audioInputStream,
        @NonNull List<MediaInputSource> mediaSources,
        @Nullable AudioOutputSink audioOutputSink,
        @NonNull AudioOutputProfile outputProfile,
        @NonNull AgentTurnPolicy initialTurnPolicy,
        @Nullable ModelRef modelOverride,
        @NonNull RealtimeSessionMode mode,
        @Nullable byte[] initialPreRollPcm16,
        int initialPreRollSampleRateHz) {

    public RealtimeSessionRequest {
        Objects.requireNonNull(agentId, "agentId");
        mediaSources = List.copyOf(Objects.requireNonNull(mediaSources, "mediaSources"));
        Objects.requireNonNull(outputProfile, "outputProfile");
        Objects.requireNonNull(initialTurnPolicy, "initialTurnPolicy");
        Objects.requireNonNull(mode, "mode");
        initialPreRollPcm16 = initialPreRollPcm16 != null ? initialPreRollPcm16.clone() : null;
    }

    @Nullable
    @Override
    public byte[] initialPreRollPcm16() {
        return initialPreRollPcm16 != null ? initialPreRollPcm16.clone() : null;
    }

    public boolean autoCloseAfterSingleTurn() {
        return mode == RealtimeSessionMode.SINGLE_TURN_QA;
    }

    public boolean ambientBackgroundStream() {
        return mode == RealtimeSessionMode.AMBIENT_COMPANION;
    }
}
