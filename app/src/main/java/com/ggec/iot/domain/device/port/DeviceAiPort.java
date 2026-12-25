package com.ggec.iot.domain.device.port;

import androidx.annotation.NonNull;

import com.ggec.iot.domain.ai.model.AiAudioTransportMode;
import com.ggec.iot.domain.ai.model.AiToolResult;
import com.ggec.iot.domain.ai.model.AiToolSpec;

import java.util.List;
import java.util.function.Consumer;

/**
 * 设备侧 AI 能力抽象端口：由具体设备的 provider（如 AI 吊坠）实现，App 层只消费抽象与信号，
 * 不感知底层 BLE/Opus/JPEG 或设备私有协议细节。
 */
public interface DeviceAiPort {

    int ERR_BUSY = 11;
    int ERR_NOT_READY = 16;

    /** 该设备支持的 AI 语音上行模式（系统通信通道 vs 私有协议音频流）。 */
    @NonNull
    AiAudioTransportMode audioTransportMode();

    /** 设备协议链路当前是否就绪。 */
    boolean isConnected();

    /** 设备当前 AV 流是否处于活跃状态（status=1|2）。 */
    default boolean isAvStreamActive() {
        return false;
    }

    /** 设备当前 AV 流是否带视频/图片（av_type=0）。 */
    default boolean isAvVideoEnabled() {
        return false;
    }

    /** 该设备向 AI 模型暴露的 Function Calling 工具清单。 */
    @NonNull
    List<AiToolSpec> tools();

    /** 执行一个设备工具（由具体 Biz 层实现具体策略并返回数据）。 */
    void executeTool(@NonNull String name,
                     @NonNull String argumentsJson,
                     @NonNull Consumer<AiToolResult> callback);

    /** 实时 PCM16 单声道上行音频流消费者（仅 {@link AiAudioTransportMode#DEVICE_PRIVATE_STREAM} 使用）。 */
    interface PcmConsumer {
        void onPcm16(@NonNull byte[] pcm16Mono, int sampleRateHz);
    }

    /** 实时自适应 JPEG 图片流消费者（AV 模式下有新图即事件推送）。 */
    interface ImageConsumer {
        void onJpeg(@NonNull byte[] jpegBytes, long timestampMs);
    }

    /** 订阅设备私有协议解码后的实时 PCM16 上行流。 */
    @NonNull
    Subscription subscribeAudioStream(@NonNull PcmConsumer consumer);

    /** 订阅设备私有协议解码后的实时自适应 JPEG 图片流。 */
    @NonNull
    default Subscription subscribeImageStream(@NonNull ImageConsumer consumer) {
        return () -> {
        };
    }

    /** 订阅设备主动发起的 AI 会话信令事件。 */
    @NonNull
    Subscription observeSessionEvents(@NonNull Consumer<SessionEvent> listener);

    /** 设置是否由 App 侧协调器接管 OpenRequested 的 ACK/NCK 应答。 */
    void setManualOpenReply(boolean manual);

    /** 接受设备发起的 AI 会话打开请求（ACK）。 */
    void acceptSessionOpen();

    /** 拒绝设备发起的 AI 会话打开请求（NCK + 错误码）。 */
    void rejectSessionOpen(int errorCode);

    /** App 主动结束当前设备 AI 会话。 */
    void endSession();

    /** App 主动发起 AI 语音对话时启动设备 AV 流（音频 + 缓存图片流）。 */
    default void startAppStream() {
    }

    /** App 主动结束 AI 语音对话时停止由本次对话启动的设备 AV 流。 */
    default void stopAppStream() {
    }

    /** 设备当前 AI 开关状态：-1=未知，0=关，1=开。 */
    default int aiEnableState() {
        return -1;
    }

    /** 查询设备 AI 开关状态（CmdAiEnable GET）。 */
    default void refreshAiEnable() {
    }

    /** 设置设备 AI 开关状态（CmdAiEnable SET）。 */
    default void setAiEnable(boolean enabled) {
    }

    /** 向设备同步手机当前联网状态。 */
    void notifyNetworkState(boolean online);

    /** 设备端上报的 AI 会话事件。 */
    sealed interface SessionEvent {
        record OpenRequested(int sessionId, int avType) implements SessionEvent {
        }

        record StopRequested(int sessionId, int reason) implements SessionEvent {
        }

        record StatusChanged(int status) implements SessionEvent {
        }

        record AiEnableChanged(boolean enabled) implements SessionEvent {
        }

        record AvStreamChanged(boolean active, boolean hasVideo) implements SessionEvent {
        }

        record Disconnected() implements SessionEvent {
        }
    }
}
