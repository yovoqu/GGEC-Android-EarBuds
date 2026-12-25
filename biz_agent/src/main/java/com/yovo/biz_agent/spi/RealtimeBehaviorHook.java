package com.yovo.biz_agent.spi;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.yovo.biz_agent.model.media.AudioStreamDescriptor;
import com.yovo.biz_agent.model.model.ModelCapability;
import com.yovo.biz_agent.model.session.AgentActivityState;
import com.yovo.biz_agent.model.session.AgentDuplex;
import com.yovo.biz_agent.model.session.RealtimeSessionMode;
import com.yovo.biz_agent.model.tool.ToolSpec;

import java.util.Set;

/**
 * 实时流特性策略钩子（公共 RealtimeRunner 通过此 SPI 委托具体特性 Agent 按模式决策，
 * 公共内核绝不硬编码陪伴模式/stay_silent/PTT 规则）。
 */
public interface RealtimeBehaviorHook {

    RealtimeBehaviorHook DEFAULT = new RealtimeBehaviorHook() {
    };

    /** 按会话模式与双工制式返回就绪活动态（主动陪伴 -> SILENT_LISTENING，半双工按压 -> STANDBY，全双工 -> LISTENING）。 */
    @NonNull
    default AgentActivityState idleReadyState(@NonNull RealtimeSessionMode mode, @NonNull AgentDuplex duplex) {
        return idleReadyState(mode);
    }

    /** 按会话模式返回就绪活动态。 */
    @NonNull
    default AgentActivityState idleReadyState(@NonNull RealtimeSessionMode mode) {
        return mode == RealtimeSessionMode.AMBIENT_COMPANION
                ? AgentActivityState.SILENT_LISTENING
                : AgentActivityState.LISTENING;
    }

    /**
     * 当前模式与双工下，未处于「用户即时消息输入期」时是否闭合云端音频上行闸门（长连热备按压推流）。
     * 为 true 时仅在收到 {@code InstantMessageSignal.BeginAudio} 后开闸推音频，松手提交后立即关闸。
     */
    default boolean requiresInstantMessageUplinkGate(
            @NonNull RealtimeSessionMode mode,
            @NonNull AgentDuplex duplex) {
        return false;
    }

    /** 在给定音频流、会话模式与显式直接提问态时，是否启用本地能量门控 VAD。 */
    default boolean shouldUseLocalSpeechGate(
            @NonNull AudioStreamDescriptor stream,
            @NonNull RealtimeSessionMode mode,
            boolean explicitTurnActive) {
        return false;
    }

    /** 按当前会话模式、双工制式与模型能力返回云端 TurnDetection 偏好。 */
    @NonNull
    default TurnDetectionPreference turnDetectionPreference(
            @NonNull RealtimeSessionMode mode,
            @NonNull AgentDuplex duplex,
            @NonNull Set<ModelCapability> modelCapabilities) {
        if (mode == RealtimeSessionMode.SINGLE_TURN_QA) {
            return TurnDetectionPreference.MANUAL_COMMIT;
        }
        return duplex == AgentDuplex.HALF_DUPLEX
                ? TurnDetectionPreference.SERVER_VAD_NO_BARGE_IN
                : TurnDetectionPreference.SERVER_VAD_BARGE_IN;
    }

    /** 当前模式下是否向云端模型暴露某个工具（如主动通话时过滤 stay_silent，陪伴态启用）。 */
    default boolean shouldExposeTool(@NonNull RealtimeSessionMode mode, @NonNull ToolSpec tool) {
        return true;
    }

    /** 按当前模式附加给系统提示词的行为指令（模式原地切换时随 session.update 下发）。 */
    @Nullable
    default String modeInstructionDirective(
            @NonNull RealtimeSessionMode mode,
            @NonNull Set<ModelCapability> modelCapabilities) {
        return null;
    }

    /** 显式提问结束提交时附加的单轮覆写指令（可空）。 */
    @Nullable
    default String explicitTurnCommitInstructions(@NonNull Set<ModelCapability> modelCapabilities) {
        return null;
    }

    /** 显式提问结束后是否等待本轮播报排空并自动关闭会话（如短时单轮问答）。 */
    default boolean autoCloseAfterExplicitTurnReply(@NonNull RealtimeSessionMode mode) {
        return mode == RealtimeSessionMode.SINGLE_TURN_QA;
    }

    enum TurnDetectionPreference {
        SERVER_VAD_BARGE_IN,
        SERVER_VAD_NO_BARGE_IN,
        SEMANTIC_VAD_LOW_EAGERNESS,
        SEMANTIC_VAD_BARGE_IN,
        MANUAL_COMMIT
    }
}
