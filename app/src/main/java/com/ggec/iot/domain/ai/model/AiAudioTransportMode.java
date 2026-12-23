package com.ggec.iot.domain.ai.model;

/**
 * AI 语音对话的上行音频传输模式。
 *
 * <p>App 侧只感知模式枚举，不关心底层传输细节：
 * <ul>
 *   <li>{@link #SYSTEM_COMMUNICATION}：走系统标准通信通道（HFP / 听筒 / 扬声器，使用本机或蓝牙通话麦）；</li>
 *   <li>{@link #DEVICE_PRIVATE_STREAM}：走设备私有协议上行音频流（编解码与链路传输完全封装在对应 Biz 层）。</li>
 * </ul>
 * </p>
 */
public enum AiAudioTransportMode {
    SYSTEM_COMMUNICATION,
    DEVICE_PRIVATE_STREAM
}
