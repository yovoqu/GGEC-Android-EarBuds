package com.yovo.biz_agent.api;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.yovo.biz_agent.model.media.MediaFrame;
import com.yovo.biz_agent.model.wakeup.CompanionPreferences;
import com.yovo.biz_agent.model.wakeup.EndpointCapabilities;
import com.yovo.biz_agent.model.wakeup.EndpointTrigger;
import com.yovo.biz_agent.model.wakeup.ProactiveDeliveryEvent;
import com.yovo.biz_agent.model.wakeup.ProactivityPolicy;
import com.yovo.biz_agent.model.wakeup.WakeupPolicy;
import com.yovo.biz_agent.model.wakeup.WakeupStandbyStatus;
import com.yovo.biz_agent.spi.VisualUnderstandingStrategy;
import com.yovo.biz_agent.spi.WakeupDetector;

import java.util.function.Consumer;

/**
 * 平台级离线唤醒路由、终端能力声明与主动性治理控制面（零设备耦合、零特定 Agent 耦合、零双向对话态同步）。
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

    /** 更新主动陪伴灵敏度、免打扰时段、帮助领域、触达渠道与采样偏好配置。 */
    default void setCompanionPreferences(@NonNull CompanionPreferences preferences) {
    }

    /** 返回当前生效的主动陪伴配置。 */
    @NonNull
    default CompanionPreferences companionPreferences() {
        return CompanionPreferences.DEFAULT;
    }

    /** 订阅经门控放行的多模态主动陪伴触达事件。 */
    @NonNull
    default AgentSubscription observeProactiveDeliveries(@NonNull Consumer<ProactiveDeliveryEvent> listener) {
        return () -> {
        };
    }

    /** 替换持续视觉理解策略实现（如异步 VLM、原生实时视觉或混合双轨）。 */
    default void setVisualUnderstandingStrategy(@NonNull VisualUnderstandingStrategy strategy) {
    }

    /** 仅返回离线待命布防态（DORMANT / ARMED / VERIFYING），绝不镜像活跃会话状态。 */
    @NonNull
    WakeupStandbyStatus standbyStatus();

    /** 投递统一触发信号（显式会话、物理 VAD、环境流状态、主动例程事件或断连）。 */
    void dispatchTrigger(@NonNull EndpointTrigger trigger);

    /** 向唤醒路由器馈送低功耗监听期 PCM16 帧（仅在无活跃会话时由 L1/L2 级联漏斗处理）。 */
    void feedStandbyAudio(@NonNull String endpointId, @NonNull byte[] pcm16Mono, int sampleRateHz);

    /**
     * 馈送独立环境视觉帧（无需建立实时语音 WebSocket 会话即可刷新最新视觉感知缓存、
     * 滚动场景记忆与多模态主动陪伴管线）。
     */
    default void ingestAmbientVisualFrame(@NonNull MediaFrame frame) {
    }

    /** 订阅两级唤醒命中、物理直问路由与离线待命态变化。 */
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

        /** 单一物理 VAD 策略（{@code PHYSICAL_ONLY}）下，直接路由为显式用户语音活动起点。 */
        default void onPhysicalActivityStart(
                @NonNull String endpointId,
                boolean standaloneAudio,
                boolean allowEphemeral,
                @Nullable String turnToken) {
        }

        /** 单一物理 VAD 策略下，路由为显式用户语音活动提交。 */
        default void onPhysicalActivityEnd(
                @NonNull String endpointId,
                boolean standaloneAudio,
                @Nullable String turnToken) {
        }

        default void onStandbyStatusChanged(@NonNull WakeupStandbyStatus status) {
        }
    }
}
