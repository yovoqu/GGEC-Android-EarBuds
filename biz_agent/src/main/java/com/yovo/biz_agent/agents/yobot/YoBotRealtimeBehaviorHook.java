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
 * Orthogonal realtime behavior hook for YoBot across touch-to-talk, ambient companion,
 * interactive voice call, and single-turn quick Q&A modes.
 */
final class YoBotRealtimeBehaviorHook implements RealtimeBehaviorHook {

    private static final String DIRECT_REPLY_OVERRIDE =
            "The user explicitly engaged you by touch or direct trigger. "
                    + "Answer immediately, warmly, and concisely in natural spoken language (1-3 crisp sentences, no Markdown or bullet lists). "
                    + "Do NOT call stay_silent.";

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
                    "[MODE: TOUCH-TO-TALK]\n"
                            + "- Every turn is explicitly triggered by user touch; respond immediately in 1-3 crisp spoken sentences without Markdown, URLs, or bullet lists.\n"
                            + "- Never call stay_silent.";
            case AMBIENT_COMPANION -> modelCapabilities.contains(ModelCapability.TOOL_CALLING)
                    ? "[MODE: AMBIENT COMPANION]\n"
                            + "- Default to SILENCE. Do not narrate ordinary surroundings or third-party conversations.\n"
                            + "- Intervene ONLY when directly addressed OR when an enabled proactive domain has a concrete, immediate reason to assist.\n"
                            + "- Keep proactive speech to 1-2 short, calm spoken sentences (no Markdown or bullet lists); invoke stay_silent immediately when no interruption is warranted."
                    : "[MODE: AMBIENT COMPANION]\n"
                            + "- Default to SILENCE. Do not narrate ordinary surroundings or third-party conversations.\n"
                            + "- Speak briefly (1-2 calm spoken sentences, no Markdown) ONLY when directly addressed or when an urgent reason to assist arises.";
            case INTERACTIVE_CALL ->
                    "[MODE: INTERACTIVE VOICE CALL]\n"
                            + "- Engage in natural back-and-forth spoken conversation (1-3 concise sentences, no Markdown, URLs, or bullet lists).\n"
                            + "- Never call stay_silent.";
            case SINGLE_TURN_QA ->
                    "[MODE: QUICK Q&A]\n"
                            + "- Answer directly in 1-2 natural spoken sentences (no Markdown or bullet lists).\n"
                            + "- Never call stay_silent.";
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
