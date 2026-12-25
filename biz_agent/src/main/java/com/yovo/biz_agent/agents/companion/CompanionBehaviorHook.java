package com.yovo.biz_agent.agents.companion;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.yovo.biz_agent.spi.RealtimeBehaviorHook;
import com.yovo.biz_agent.model.session.AgentActivityState;
import com.yovo.biz_agent.model.session.AgentDuplex;
import com.yovo.biz_agent.model.media.AudioStreamDescriptor;
import com.yovo.biz_agent.model.model.ModelCapability;

import java.util.Set;

/** 主动式陪伴 Agent 私有实时流策略：静默感知态为 OBSERVING，无内建 VAD 流自动启用本地门控。 */
final class CompanionBehaviorHook implements RealtimeBehaviorHook {

    @NonNull
    @Override
    public AgentActivityState idleReadyState() {
        return AgentActivityState.OBSERVING;
    }

    @Override
    public boolean shouldUseLocalSpeechGate(
            @NonNull AudioStreamDescriptor stream,
            boolean explicitTurnActive) {
        return !stream.vadEmbedded() && !explicitTurnActive;
    }

    @NonNull
    @Override
    public TurnDetectionPreference turnDetectionPreference(
            @NonNull AgentDuplex duplex,
            @NonNull Set<ModelCapability> modelCapabilities) {
        if (modelCapabilities.contains(ModelCapability.SEMANTIC_VAD)) {
            return TurnDetectionPreference.SEMANTIC_VAD_LOW_EAGERNESS;
        }
        return TurnDetectionPreference.SERVER_VAD_BARGE_IN;
    }

    @Nullable
    @Override
    public String explicitTurnCommitInstructions(@NonNull Set<ModelCapability> modelCapabilities) {
        return CompanionPromptPolicy.DIRECT_REPLY_OVERRIDE;
    }

    @Override
    public boolean autoCloseAfterExplicitTurnReply(boolean ambientStreamActive) {
        return !ambientStreamActive;
    }
}
