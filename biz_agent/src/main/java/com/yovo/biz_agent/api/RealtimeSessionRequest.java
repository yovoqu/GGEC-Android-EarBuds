package com.yovo.biz_agent.api;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.yovo.biz_agent.model.media.AudioOutputProfile;
import com.yovo.biz_agent.model.model.ModelRef;
import com.yovo.biz_agent.model.session.AgentDuplex;
import com.yovo.biz_agent.model.session.RealtimeSessionMode;

import java.util.Objects;

/** 打开或附着一条实时流会话的纯抽象请求包（零硬件/UI 概念，统一承载三种实时会话模式与两级唤醒 Pre-roll）。 */
public record RealtimeSessionRequest(
        @NonNull String agentId,
        @Nullable String reuseSessionId,
        @Nullable AudioInputStream audioInputStream,
        @Nullable VisualInputStream visualInputStream,
        @Nullable AudioOutputSink audioOutputSink,
        @NonNull AudioOutputProfile outputProfile,
        @NonNull AgentDuplex initialDuplex,
        @Nullable ModelRef modelOverride,
        @NonNull RealtimeSessionMode mode,
        boolean autoCloseAfterSingleTurn,
        boolean ambientBackgroundStream,
        @Nullable byte[] initialPreRollPcm16,
        int initialPreRollSampleRateHz) {

    public RealtimeSessionRequest(
            @NonNull String agentId,
            @Nullable String reuseSessionId,
            @Nullable AudioInputStream audioInputStream,
            @Nullable VisualInputStream visualInputStream,
            @Nullable AudioOutputSink audioOutputSink,
            @NonNull AudioOutputProfile outputProfile,
            @NonNull AgentDuplex initialDuplex,
            @Nullable ModelRef modelOverride,
            @NonNull RealtimeSessionMode mode,
            @Nullable byte[] initialPreRollPcm16,
            int initialPreRollSampleRateHz) {
        this(agentId, reuseSessionId, audioInputStream, visualInputStream, audioOutputSink,
                outputProfile, initialDuplex, modelOverride, mode,
                mode == RealtimeSessionMode.SINGLE_TURN_QA,
                mode == RealtimeSessionMode.AMBIENT_COMPANION,
                initialPreRollPcm16, initialPreRollSampleRateHz);
    }

    public RealtimeSessionRequest(
            @NonNull String agentId,
            @Nullable String reuseSessionId,
            @Nullable AudioInputStream audioInputStream,
            @Nullable VisualInputStream visualInputStream,
            @Nullable AudioOutputSink audioOutputSink,
            @NonNull AudioOutputProfile outputProfile,
            @NonNull AgentDuplex initialDuplex,
            @Nullable ModelRef modelOverride,
            boolean autoCloseAfterSingleTurn,
            boolean ambientBackgroundStream,
            @Nullable byte[] initialPreRollPcm16,
            int initialPreRollSampleRateHz) {
        this(agentId, reuseSessionId, audioInputStream, visualInputStream, audioOutputSink,
                outputProfile, initialDuplex, modelOverride,
                inferMode(autoCloseAfterSingleTurn, ambientBackgroundStream),
                autoCloseAfterSingleTurn, ambientBackgroundStream,
                initialPreRollPcm16, initialPreRollSampleRateHz);
    }

    public RealtimeSessionRequest(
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
        this(agentId, reuseSessionId, audioInputStream, visualInputStream, audioOutputSink,
                outputProfile, initialDuplex, modelOverride,
                inferMode(autoCloseAfterSingleTurn, ambientBackgroundStream),
                autoCloseAfterSingleTurn, ambientBackgroundStream, null, 16_000);
    }

    public RealtimeSessionRequest {
        Objects.requireNonNull(agentId, "agentId");
        Objects.requireNonNull(outputProfile, "outputProfile");
        Objects.requireNonNull(initialDuplex, "initialDuplex");
        Objects.requireNonNull(mode, "mode");
    }

    @NonNull
    private static RealtimeSessionMode inferMode(boolean singleTurn, boolean ambient) {
        if (singleTurn) {
            return RealtimeSessionMode.SINGLE_TURN_QA;
        }
        return ambient ? RealtimeSessionMode.AMBIENT_COMPANION : RealtimeSessionMode.INTERACTIVE_CALL;
    }
}
