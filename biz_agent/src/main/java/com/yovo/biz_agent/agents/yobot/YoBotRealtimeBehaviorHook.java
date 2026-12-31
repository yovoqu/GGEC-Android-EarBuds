package com.yovo.biz_agent.agents.yobot;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.yovo.biz_agent.model.media.AudioStreamDescriptor;
import com.yovo.biz_agent.model.model.ModelCapability;
import com.yovo.biz_agent.model.session.AgentTurnPolicy;
import com.yovo.biz_agent.model.session.RealtimeSessionMode;
import com.yovo.biz_agent.model.tool.ToolSpec;
import com.yovo.biz_agent.spi.RealtimeBehaviorHook;

import java.util.Set;

/**
 * YoBot Personal Agent 实时行为策略钩子（四态正交调度，零 UI 状态耦合）：
 * <ul>
 *   <li>{@link RealtimeSessionMode#TOUCH_TO_TALK}：默认闭合上行闸门 + {@code MANUAL_COMMIT}，仅在显式触摸/按住期间采音并必答；</li>
 *   <li>{@link RealtimeSessionMode#AMBIENT_COMPANION}：本地人声门控 + {@code AMBIENT_SILENT_OBSERVE}（禁止服务端自动开口，经核心语义仲裁放行后才回复）；</li>
 *   <li>{@link RealtimeSessionMode#INTERACTIVE_CALL}：自由实时多轮对话，高响应必答；</li>
 *   <li>{@link RealtimeSessionMode#SINGLE_TURN_QA}：单轮短问答，播报排空后自动回收。</li>
 * </ul>
 */
final class YoBotRealtimeBehaviorHook implements RealtimeBehaviorHook {

    private static final String DIRECT_REPLY_OVERRIDE =
            "The user explicitly engaged you by touch or direct trigger. Answer immediately, warmly, and concisely. Do NOT call stay_silent.";

    @Override
    public boolean requiresManualHoldUplinkGate(
            @NonNull RealtimeSessionMode mode,
            @NonNull AgentTurnPolicy turnPolicy) {
        return mode == RealtimeSessionMode.SINGLE_TURN_QA
                || mode == RealtimeSessionMode.TOUCH_TO_TALK;
    }

    @Override
    public boolean shouldUseLocalSpeechGate(
            @NonNull AudioStreamDescriptor stream,
            @NonNull RealtimeSessionMode mode,
            boolean explicitHoldActive) {
        return mode == RealtimeSessionMode.AMBIENT_COMPANION
                && !stream.vadEmbedded()
                && !stream.hardwareGated()
                && !explicitHoldActive;
    }

    @NonNull
    @Override
    public TurnDetectionPreference turnDetectionPreference(
            @NonNull RealtimeSessionMode mode,
            @NonNull AgentTurnPolicy turnPolicy,
            @NonNull Set<ModelCapability> modelCapabilities) {
        if (mode == RealtimeSessionMode.SINGLE_TURN_QA || mode == RealtimeSessionMode.TOUCH_TO_TALK) {
            return TurnDetectionPreference.MANUAL_COMMIT;
        }
        if (mode == RealtimeSessionMode.AMBIENT_COMPANION) {
            return TurnDetectionPreference.AMBIENT_SILENT_OBSERVE;
        }
        if (turnPolicy == AgentTurnPolicy.TURN_BY_TURN) {
            return TurnDetectionPreference.SERVER_VAD_NO_BARGE_IN;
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
            case TOUCH_TO_TALK ->
                    "Operating Mode: Touch-Triggered Companion. Every incoming user turn was explicitly initiated by touch. Respond promptly, naturally, and concisely in a warm companion tone. Never call stay_silent.";
            case AMBIENT_COMPANION -> modelCapabilities.contains(ModelCapability.TOOL_CALLING)
                    ? "Operating Mode: Proactive Companion (Core-Only). You are quietly accompanying the user in the background. Only respond when explicitly invited or promoted for a core request; if any non-core background remark slips through, call stay_silent immediately without speaking."
                    : "Operating Mode: Proactive Companion (Core-Only). Remain quietly observant and only speak for core requests directed at you.";
            case INTERACTIVE_CALL ->
                    "Operating Mode: Real-Time Voice Conversation. Answer every user utterance directly, naturally, and concisely as a warm personal companion. Never stay silent.";
            case SINGLE_TURN_QA ->
                    "Operating Mode: Quick Touch Q&A. Answer the user's request directly and concisely right away.";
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
