package com.yovo.biz_agent.spi;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.yovo.biz_agent.model.media.AudioStreamDescriptor;
import com.yovo.biz_agent.model.model.ModelCapability;
import com.yovo.biz_agent.model.session.AgentTurnPolicy;
import com.yovo.biz_agent.model.session.RealtimeSessionMode;
import com.yovo.biz_agent.model.tool.ToolSpec;

import java.util.Set;

/**
 * 实时流特性策略钩子（纯运行策略 SPI，零 UI/展示状态耦合）：
 * 公共 {@code RealtimeRunner} 通过此 SPI 委托具体 Agent 插件决定 VAD、门控、工具暴露与行为指令。
 */
public interface RealtimeBehaviorHook {

    RealtimeBehaviorHook DEFAULT = new RealtimeBehaviorHook() {
    };

    /**
     * 当前模式与轮次策略下，未处于显式 {@code ActivityStart} 按住采集期时是否默认闭合上行音频闸门（如触摸触发态与单轮短问答）。
     */
    default boolean requiresManualHoldUplinkGate(
            @NonNull RealtimeSessionMode mode,
            @NonNull AgentTurnPolicy turnPolicy) {
        return mode == RealtimeSessionMode.SINGLE_TURN_QA
                || mode == RealtimeSessionMode.TOUCH_TO_TALK;
    }

    /** 在给定音频流、会话模式与显式活动态时，是否启用本地能量门控 VAD。 */
    default boolean shouldUseLocalSpeechGate(
            @NonNull AudioStreamDescriptor stream,
            @NonNull RealtimeSessionMode mode,
            boolean explicitHoldActive) {
        return false;
    }

    /** 按当前会话模式、轮次打断策略与模型能力返回云端 TurnDetection 偏好。 */
    @NonNull
    default TurnDetectionPreference turnDetectionPreference(
            @NonNull RealtimeSessionMode mode,
            @NonNull AgentTurnPolicy turnPolicy,
            @NonNull Set<ModelCapability> modelCapabilities) {
        if (mode == RealtimeSessionMode.SINGLE_TURN_QA) {
            return TurnDetectionPreference.MANUAL_COMMIT;
        }
        return turnPolicy == AgentTurnPolicy.TURN_BY_TURN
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
        /** 静默陪伴观察模式：允许服务端 VAD 断句与转写，但禁止服务端自动触发回复（create_response=false）。 */
        AMBIENT_SILENT_OBSERVE,
        MANUAL_COMMIT
    }
}
