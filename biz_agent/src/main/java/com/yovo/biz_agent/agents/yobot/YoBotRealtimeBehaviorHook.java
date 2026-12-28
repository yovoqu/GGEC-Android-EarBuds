package com.yovo.biz_agent.agents.yobot;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.yovo.biz_agent.model.media.AudioStreamDescriptor;
import com.yovo.biz_agent.model.model.ModelCapability;
import com.yovo.biz_agent.model.session.AgentDuplex;
import com.yovo.biz_agent.model.session.RealtimeSessionMode;
import com.yovo.biz_agent.model.tool.ToolSpec;
import com.yovo.biz_agent.spi.RealtimeBehaviorHook;

import java.util.Set;

/**
 * YoBot Personal Agent 实时行为策略钩子（纯运行策略，零 UI 状态耦合）。
 */
final class YoBotRealtimeBehaviorHook implements RealtimeBehaviorHook {

    private static final String DIRECT_REPLY_OVERRIDE =
            "The user explicitly addressed you. Answer directly, concisely, and helpfully right now. Do NOT call stay_silent.";

    @Override
    public boolean requiresManualHoldUplinkGate(
            @NonNull RealtimeSessionMode mode,
            @NonNull AgentDuplex duplex) {
        return mode == RealtimeSessionMode.SINGLE_TURN_QA;
    }

    @Override
    public boolean shouldUseLocalSpeechGate(
            @NonNull AudioStreamDescriptor stream,
            @NonNull RealtimeSessionMode mode,
            boolean explicitHoldActive) {
        return mode == RealtimeSessionMode.AMBIENT_COMPANION
                && !stream.vadEmbedded()
                && !explicitHoldActive;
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
        if (duplex == AgentDuplex.HALF_DUPLEX) {
            return TurnDetectionPreference.SERVER_VAD_NO_BARGE_IN;
        }
        if (mode == RealtimeSessionMode.AMBIENT_COMPANION) {
            return modelCapabilities.contains(ModelCapability.SEMANTIC_VAD)
                    ? TurnDetectionPreference.SEMANTIC_VAD_LOW_EAGERNESS
                    : TurnDetectionPreference.SERVER_VAD_BARGE_IN;
        }
        return modelCapabilities.contains(ModelCapability.SEMANTIC_VAD)
                ? TurnDetectionPreference.SEMANTIC_VAD_BARGE_IN
                : TurnDetectionPreference.SERVER_VAD_BARGE_IN;
    }

    @Override
    public boolean shouldExposeTool(@NonNull RealtimeSessionMode mode, @NonNull ToolSpec tool) {
        if (YoBotStaySilentTool.NAME.equals(tool.name())) {
            return mode == RealtimeSessionMode.AMBIENT_COMPANION;
        }
        if (YoBotEscalateReasonerTool.NAME.equals(tool.name())) {
            return mode != RealtimeSessionMode.SINGLE_TURN_QA;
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
