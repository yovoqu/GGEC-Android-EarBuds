package com.ggec.iot.domain.ai.model;

/**
 * 语音通话上行音频流输入源（用于私有协议设备模式动态切换输入口）。
 */
public enum AiAudioInputSource {
    /** 蓝牙设备私有协议实时音频流（如 AI 吊坠 / AI 记录仪）。 */
    BLUETOOTH_DEVICE,
    /** 手机内置麦克风。 */
    PHONE_MIC,
    /** 上行静音。 */
    MUTED
}
