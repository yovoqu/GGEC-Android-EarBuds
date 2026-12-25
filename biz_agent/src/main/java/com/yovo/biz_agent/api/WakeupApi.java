package com.yovo.biz_agent.api;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.yovo.biz_agent.model.wakeup.EndpointCapabilities;
import com.yovo.biz_agent.model.wakeup.EndpointTrigger;
import com.yovo.biz_agent.model.wakeup.ProactivityPolicy;
import com.yovo.biz_agent.model.wakeup.WakeupPolicy;
import com.yovo.biz_agent.model.wakeup.WakeupState;
import com.yovo.biz_agent.spi.WakeupDetector;

/**
 * 平台级多模式唤醒、终端能力声明与主动性治理控制面（零设备耦合、零特定 Agent 耦合）。
 */
public interface WakeupApi {

    /** 注册终端能力声明与默认唤醒策略（按 endpointId 隔离，如多形态外设与手机端共存）。 */
    void registerEndpoint(
            @NonNull String endpointId,
            @NonNull EndpointCapabilities capabilities,
            @NonNull WakeupPolicy defaultPolicy);

    void unregisterEndpoint(@NonNull String endpointId);

    void setWakeupPolicy(@NonNull String endpointId, @NonNull WakeupPolicy policy);

    @NonNull
    WakeupPolicy wakeupPolicy(@NonNull String endpointId);

    /** 注册 L2 可插拔唤醒检测器（如端侧 Sherpa-ONNX KWS 或云端模型语义唤醒）。 */
    void registerWakeupDetector(@NonNull WakeupDetector detector);

    void setProactivityPolicy(@NonNull ProactivityPolicy policy);

    @NonNull
    ProactivityPolicy proactivityPolicy();

    @NonNull
    WakeupState wakeupState();

    /** 投递统一触发信号（显式会话、物理 VAD、环境流状态、主动例程事件或断连）。 */
    void dispatchTrigger(@NonNull EndpointTrigger trigger);

    /** 向唤醒引擎馈送低功耗监听期 PCM16 帧（由 L1/L2 级联漏斗处理）。 */
    void feedStandbyAudio(@NonNull String endpointId, @NonNull byte[] pcm16Mono, int sampleRateHz);

    /** 订阅两级唤醒命中与唤醒状态变化，用于宿主桥接自动挂载音频流并携带 Pre-roll 建连。 */
    @NonNull
    default AgentSubscription observeWakeup(@NonNull WakeupListener listener) {
        return () -> {
        };
    }

    interface WakeupListener {
        void onHybridWakeupAccepted(
                @NonNull String endpointId,
                @Nullable String keyword,
                float confidence,
                @NonNull byte[] preRollPcm16,
                int sampleRateHz);

        /**
         * 单一物理 VAD 策略（{@code PHYSICAL_ONLY}）下，物理 VAD 信号直接路由为「用户即时消息开始」。
         *
         * @param endpointId      触发终端标识
         * @param standaloneAudio 该物理触发是否自带独立音频流（如终端未开持续媒体流时）
         * @param allowEphemeral  云端流未连接时是否允许按需临时拉起云端会话
         */
        default void onPhysicalVadInstantBegin(
                @NonNull String endpointId,
                boolean standaloneAudio,
                boolean allowEphemeral) {
        }

        /** 单一物理 VAD 策略下，物理 VAD 结束路由为「用户即时消息提交」。 */
        default void onPhysicalVadInstantCommit(
                @NonNull String endpointId,
                boolean standaloneAudio) {
        }

        default void onStateChanged(@NonNull WakeupState state) {
        }
    }
}
