package com.ggec.iot.domain.device.port;

import androidx.annotation.NonNull;

import com.ggec.iot.domain.ai.agent.AgentRealtimeMode;
import com.ggec.iot.domain.ai.model.AiAudioTransportMode;
import com.ggec.iot.domain.ai.model.AiToolResult;
import com.ggec.iot.domain.ai.model.AiToolSpec;
import com.ggec.iot.domain.device.skill.DomainDeviceSkill;

import java.util.List;
import java.util.Objects;
import java.util.function.Consumer;

/**
 * 设备无关的通用 Personal Agent 终端能力契约（Meta Muse Gadget 范式）：
 * <ul>
 *   <li>不同硬件形态（多模态穿戴终端、AIClip AI 耳机 HS02/WY01 等）各自在对应 provider 内部自治消化私有 BLE/SPP 协议，
 *       并通过 {@link DispatchProfile} 声明自身调度策略；</li>
 *   <li>通用 AI 层仅消费本契约的标准化能力声明、调度画像、媒体流与 {@link EndpointEvent}，零硬件私有协议耦合。</li>
 * </ul>
 */
public interface AgentEndpointPort {

    /**
     * 终端调度策略画像（各硬件终端在对应 Biz 适配器自声明，通用 Agent 桥接层严格按画像调度）：
     *
     * @param defaultSessionMode       打开或接管实时会话时的默认模式（主动陪伴 vs 直接对话）
     * @param retainAmbientOnUiRelease 点击返回退出全屏通话页时是否保留悬浮球继续陪伴，仅显式挂断才彻底结束
     * @param proactiveAmbientWakeup   是否支持设备端持续音视频流直接拉起主动陪伴会话
     * @param physicalVadInstantTurn   是否支持设备端物理 VAD 按键/触摸触发即时消息与空闲单轮 Q&A
     */
    record DispatchProfile(
            @NonNull AgentRealtimeMode defaultSessionMode,
            boolean retainAmbientOnUiRelease,
            boolean proactiveAmbientWakeup,
            boolean physicalVadInstantTurn) {

        /** 直接实时对话终端（如 AI 耳机 HS02/WY01、本地手机）：启动即直接对话不静默，退出即结束。 */
        public static final DispatchProfile DIRECT_CALL = new DispatchProfile(
                AgentRealtimeMode.INTERACTIVE_CALL, false, false, false);

        /** 持续多模态陪伴终端（如 AI 吊坠）：默认进入触摸触发态，支持切为主动陪伴，退出通话页退回悬浮球继续运行，仅挂断彻底结束。 */
        public static final DispatchProfile AMBIENT_WEARABLE = new DispatchProfile(
                AgentRealtimeMode.TOUCH_TO_TALK, true, true, true);

        public DispatchProfile {
            Objects.requireNonNull(defaultSessionMode, "defaultSessionMode");
        }
    }

    enum EndpointKind {
        /** 支持持续音视频感知流与设备工具的多模态穿戴终端。 */
        MULTIMODAL_WEARABLE,
        /** 标准蓝牙音频交互耳机（如 AIClip HS02 / WY01，直接走显式会话流）。 */
        AUDIO_EARBUDS,
        /** 本地手机端。 */
        LOCAL_PHONE
    }

    /** 终端唯一标识（如 "record_wearable" / "aiclip_hs" / "aiclip_wy"）。 */
    @NonNull
    String endpointId();

    @NonNull
    EndpointKind kind();

    /** 终端声明的 Agent 调度策略画像，默认直接对话。 */
    @NonNull
    default DispatchProfile dispatchProfile() {
        return DispatchProfile.DIRECT_CALL;
    }

    /** 该终端的音频上行模式（系统蓝牙通信通道 vs 私有协议音频流）。 */
    @NonNull
    AiAudioTransportMode audioTransportMode();

    /** 终端当前链路是否已就绪。 */
    boolean isConnected();

    default boolean supportsExplicitCommand() {
        return true;
    }

    default boolean supportsContinuousAmbientStream() {
        return false;
    }

    default boolean supportsHardwareVad() {
        return false;
    }

    default boolean supportsVision() {
        return false;
    }

    /** 终端是否支持设备端 AI 开关控制（如 AI 吊坠）。默认 false，由具体设备适配器按硬件能力声明。 */
    default boolean supportsDeviceAiSwitch() {
        return false;
    }

    default boolean isAmbientStreamActive() {
        return false;
    }

    default boolean isVisualStreamActive() {
        return false;
    }

    /** 当前终端封装的标准化设备技能（包含设备简介、SKILL.md 文档与全部 GET/SET/ACTION 能力）。 */
    @androidx.annotation.Nullable
    default DomainDeviceSkill deviceSkill() {
        return null;
    }

    @NonNull
    default List<AiToolSpec> tools() {
        DomainDeviceSkill skill = deviceSkill();
        return skill != null ? skill.describe().operations() : List.of();
    }

    default void executeTool(
            @NonNull String name,
            @NonNull String argumentsJson,
            @NonNull Consumer<AiToolResult> callback) {
        DomainDeviceSkill skill = deviceSkill();
        if (skill != null) {
            skill.execute(name, argumentsJson, callback);
            return;
        }
        callback.accept(AiToolResult.error("Endpoint does not support tools: " + endpointId()));
    }

    interface PcmConsumer {
        void onPcm16(@NonNull byte[] pcm16Mono, int sampleRateHz);
    }

    interface ImageConsumer {
        void onJpeg(@NonNull byte[] jpegBytes, long timestampMs);
    }

    @NonNull
    default Subscription subscribeAudioStream(@NonNull PcmConsumer consumer) {
        return () -> {
        };
    }

    @NonNull
    default Subscription subscribeImageStream(@NonNull ImageConsumer consumer) {
        return () -> {
        };
    }

    @NonNull
    Subscription observeEvents(@NonNull Consumer<EndpointEvent> listener);

    /** 宿主发起会话时请求开启终端私有媒体流（非私有流设备为空操作）。 */
    default void startMediaStream() {
    }

    /** 宿主结束会话时请求关闭由本次会话启动的终端私有媒体流。 */
    default void stopMediaStream() {
    }

    /** 同步宿主网络可达状态（是否下发私有协议由具体终端适配器内部自治决定）。 */
    default void syncHostNetworkState(boolean online) {
    }

    /** 同步宿主全局 AI 开关状态（是否下发私有协议由具体终端适配器内部自治决定）。 */
    default void syncHostAiEnable(boolean enabled) {
    }

    /** 请求刷新远端 AI 开关状态（可选）。 */
    default void refreshEndpointAiEnable() {
    }

    /** 设备无关的标准化终端事件。 */
    sealed interface EndpointEvent {
        /** 显式发起会话（如按键/手势/终端会话命令，私有握手 ACK/NCK 已在终端适配器内部自治完成）。 */
        record SessionStartRequested(boolean singleTurn) implements EndpointEvent {
        }

        /** 显式结束会话。 */
        record SessionStopRequested() implements EndpointEvent {
        }

        /**
         * 终端物理 VAD 信号变化（由具体设备 Biz 适配器将私有按键/会话命令统一封装投影至此）。
         *
         * @param speaking        true 表示用户触发即时消息开始，false 表示结束
         * @param confidence      置信度 [0, 1]
         * @param standaloneAudio 本次物理触发是否携带独立音频流（如终端未开持续媒体流时）
         * @param turnToken       可选的回合关联标识（如设备端会话序号），用于防乱序与防串台
         */
        record PhysicalVadChanged(
                boolean speaking,
                float confidence,
                boolean standaloneAudio,
                @androidx.annotation.Nullable String turnToken) implements EndpointEvent {
            public PhysicalVadChanged(boolean speaking, float confidence) {
                this(speaking, confidence, false, null);
            }

            public PhysicalVadChanged(boolean speaking, float confidence, boolean standaloneAudio) {
                this(speaking, confidence, standaloneAudio, null);
            }
        }

        /** 持续环境感知流状态变化（仅支持持续流的终端发射）。 */
        record AmbientStreamChanged(boolean audioActive, boolean visualActive) implements EndpointEvent {
        }

        /** 终端侧同步来的全局 AI 开关状态。 */
        record GlobalAiEnableSynced(boolean enabled) implements EndpointEvent {
        }

        /** 终端连接就绪，宿主可同步挂载该终端提供的工具集合。 */
        record Connected() implements EndpointEvent {
        }

        /** 终端提供的工具列表发生动态变化，宿主应重新同步该终端命名空间下的工具。 */
        record ToolsChanged() implements EndpointEvent {
        }

        /** 终端断连。 */
        record Disconnected() implements EndpointEvent {
        }
    }
}
