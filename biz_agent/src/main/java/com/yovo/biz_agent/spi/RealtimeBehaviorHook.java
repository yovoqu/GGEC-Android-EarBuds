package com.yovo.biz_agent.spi;


import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.yovo.biz_agent.model.session.AgentActivityState;
import com.yovo.biz_agent.model.session.AgentDuplex;
import com.yovo.biz_agent.model.media.AudioStreamDescriptor;
import com.yovo.biz_agent.model.model.ModelCapability;

import java.util.Set;

/**
 * 实时流特性策略钩子（公共 RealtimeRunner 通过此 SPI 委托具体特性 Agent 决策，
 * 公共内核绝不硬编码陪伴模式/stay_silent/PTT 规则）。
 */
public interface RealtimeBehaviorHook {

    RealtimeBehaviorHook DEFAULT = new RealtimeBehaviorHook() {
    };

    /** 初始就绪活动态（例如持续观察型返回 OBSERVING，标准通话返回 LISTENING）。 */
    @NonNull
    default AgentActivityState idleReadyState() {
        return AgentActivityState.LISTENING;
    }

    /** 在给定音频流与当前是否处于显式直接提问态时，是否启用本地能量门控 VAD。 */
    default boolean shouldUseLocalSpeechGate(
            @NonNull AudioStreamDescriptor stream,
            boolean explicitTurnActive) {
        return false;
    }

    /** 会话启动或热切时使用的云端 TurnDetection 偏好。 */
    @NonNull
    default TurnDetectionPreference turnDetectionPreference(
            @NonNull AgentDuplex duplex,
            @NonNull Set<ModelCapability> modelCapabilities) {
        return duplex == AgentDuplex.HALF_DUPLEX
                ? TurnDetectionPreference.MANUAL_COMMIT
                : TurnDetectionPreference.SERVER_VAD_BARGE_IN;
    }

    /** 显式提问结束提交时附加的单轮覆写指令（可空）。 */
    @Nullable
    default String explicitTurnCommitInstructions(@NonNull Set<ModelCapability> modelCapabilities) {
        return null;
    }

    /** 显式提问结束后是否等待本轮播报排空并自动关闭会话（如短时单轮问答）。 */
    default boolean autoCloseAfterExplicitTurnReply(boolean ambientStreamActive) {
        return false;
    }

    enum TurnDetectionPreference {
        SERVER_VAD_BARGE_IN,
        SEMANTIC_VAD_LOW_EAGERNESS,
        MANUAL_COMMIT
    }
}
