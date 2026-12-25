package com.yovo.biz_agent.agents.voice;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.yovo.biz_agent.spi.RealtimeBehaviorHook;
import com.yovo.biz_agent.model.session.AgentActivityState;
import com.yovo.biz_agent.model.session.AgentDuplex;
import com.yovo.biz_agent.model.media.AudioStreamDescriptor;
import com.yovo.biz_agent.model.model.ModelCapability;

import java.util.Set;

/** 交互式语音通话 Agent 私有实时策略：直通拾音、支持全双工/半双工 PTT 与单轮短会话排空收尾。 */
final class VoiceDialogBehaviorHook implements RealtimeBehaviorHook {

    @NonNull
    @Override
    public AgentActivityState idleReadyState() {
        return AgentActivityState.LISTENING;
    }

    @Override
    public boolean shouldUseLocalSpeechGate(
            @NonNull AudioStreamDescriptor stream,
            boolean explicitTurnActive) {
        return false;
    }

    @NonNull
    @Override
    public TurnDetectionPreference turnDetectionPreference(
            @NonNull AgentDuplex duplex,
            @NonNull Set<ModelCapability> modelCapabilities) {
        return duplex == AgentDuplex.HALF_DUPLEX
                ? TurnDetectionPreference.MANUAL_COMMIT
                : TurnDetectionPreference.SERVER_VAD_BARGE_IN;
    }

    @Nullable
    @Override
    public String explicitTurnCommitInstructions(@NonNull Set<ModelCapability> modelCapabilities) {
        return "Answer the user's direct question clearly and concisely in their language.";
    }

    @Override
    public boolean autoCloseAfterExplicitTurnReply(boolean ambientStreamActive) {
        return !ambientStreamActive;
    }
}
