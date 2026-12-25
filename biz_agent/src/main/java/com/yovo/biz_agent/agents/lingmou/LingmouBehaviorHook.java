package com.yovo.biz_agent.agents.lingmou;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.yovo.biz_agent.model.media.AudioStreamDescriptor;
import com.yovo.biz_agent.model.model.ModelCapability;
import com.yovo.biz_agent.model.session.AgentActivityState;
import com.yovo.biz_agent.model.session.AgentDuplex;
import com.yovo.biz_agent.model.session.RealtimeSessionMode;
import com.yovo.biz_agent.model.tool.ToolSpec;
import com.yovo.biz_agent.spi.RealtimeBehaviorHook;

import java.util.Set;

/**
 * 灵眸（Lingmou）统一实时行为钩子：按 {@link RealtimeSessionMode} 精准调度三态行为，
 * 彻底取代旧双轨（VoiceDialog + Lingmou）架构。
 */
final class LingmouBehaviorHook implements RealtimeBehaviorHook {

    private static final String DIRECT_REPLY_OVERRIDE =
            "The user explicitly addressed you. Answer directly, concisely, and helpfully right now. Do NOT call stay_silent.";

    @NonNull
    @Override
    public AgentActivityState idleReadyState(@NonNull RealtimeSessionMode mode, @NonNull AgentDuplex duplex) {
        if (mode == RealtimeSessionMode.AMBIENT_COMPANION) {
            return AgentActivityState.SILENT_LISTENING;
        }
        if (mode == RealtimeSessionMode.INTERACTIVE_CALL && duplex == AgentDuplex.HALF_DUPLEX) {
            return AgentActivityState.CONNECTED_READY;
        }
        return AgentActivityState.LISTENING;
    }

    @NonNull
    @Override
    public AgentActivityState idleReadyState(@NonNull RealtimeSessionMode mode) {
        return mode == RealtimeSessionMode.AMBIENT_COMPANION
                ? AgentActivityState.SILENT_LISTENING
                : AgentActivityState.LISTENING;
    }

    @Override
    public boolean requiresInstantMessageUplinkGate(
            @NonNull RealtimeSessionMode mode,
            @NonNull AgentDuplex duplex) {
        // 半双工交互通话：保持云端 WebSocket 长连热备，默认关闸不传噪音；用户按住 AI 形象发即时消息时开闸推流。
        return mode == RealtimeSessionMode.INTERACTIVE_CALL && duplex == AgentDuplex.HALF_DUPLEX;
    }

    @Override
    public boolean shouldUseLocalSpeechGate(
            @NonNull AudioStreamDescriptor stream,
            @NonNull RealtimeSessionMode mode,
            boolean explicitTurnActive) {
        return mode == RealtimeSessionMode.AMBIENT_COMPANION
                && !stream.vadEmbedded()
                && !explicitTurnActive;
    }

    @NonNull
    @Override
    public TurnDetectionPreference turnDetectionPreference(
            @NonNull RealtimeSessionMode mode,
            @NonNull AgentDuplex duplex,
            @NonNull Set<ModelCapability> modelCapabilities) {
        if (mode == RealtimeSessionMode.SINGLE_TURN_QA) {
            return TurnDetectionPreference.MANUAL_COMMIT;
        }
        if (mode == RealtimeSessionMode.AMBIENT_COMPANION) {
            return modelCapabilities.contains(ModelCapability.SEMANTIC_VAD)
                    ? TurnDetectionPreference.SEMANTIC_VAD_LOW_EAGERNESS
                    : TurnDetectionPreference.SERVER_VAD_NO_BARGE_IN;
        }
        // INTERACTIVE_CALL：半双工走按压即时消息 MANUAL_COMMIT；全双工走高响应语义/服务端 VAD 自由说
        if (duplex == AgentDuplex.HALF_DUPLEX) {
            return TurnDetectionPreference.MANUAL_COMMIT;
        }
        return modelCapabilities.contains(ModelCapability.SEMANTIC_VAD)
                ? TurnDetectionPreference.SEMANTIC_VAD_BARGE_IN
                : TurnDetectionPreference.SERVER_VAD_BARGE_IN;
    }

    @Override
    public boolean shouldExposeTool(@NonNull RealtimeSessionMode mode, @NonNull ToolSpec tool) {
        if (LingmouStaySilentTool.NAME.equals(tool.name())) {
            return mode == RealtimeSessionMode.AMBIENT_COMPANION;
        }
        return true;
    }

    @Nullable
    @Override
    public String modeInstructionDirective(
            @NonNull RealtimeSessionMode mode,
            @NonNull Set<ModelCapability> modelCapabilities) {
        return switch (mode) {
            case AMBIENT_COMPANION -> modelCapabilities.contains(ModelCapability.TOOL_CALLING)
                    ? "Operating Mode: Silent Ambient Companion. Stay quietly observant; call stay_silent whenever ambient audio or background noise does not address you or require assistance."
                    : "Operating Mode: Silent Ambient Companion. Only speak when directly addressed or when truly helpful.";
            case INTERACTIVE_CALL ->
                    "Operating Mode: Interactive Multi-Turn Voice Call. Answer every user utterance directly, naturally, and concisely in a conversational tone. Never stay silent.";
            case SINGLE_TURN_QA ->
                    "Operating Mode: Direct Voice Q&A. Answer the user's question directly and concisely right away.";
        };
    }

    @Nullable
    @Override
    public String explicitTurnCommitInstructions(@NonNull Set<ModelCapability> modelCapabilities) {
        return DIRECT_REPLY_OVERRIDE;
    }

    @Override
    public boolean autoCloseAfterExplicitTurnReply(@NonNull RealtimeSessionMode mode) {
        return mode == RealtimeSessionMode.SINGLE_TURN_QA;
    }
}
