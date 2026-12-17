package com.ggec.iot.domain.ai.port;

/**
 * 语音通话统一双向音频路由：同时作用于系统的通信输入（麦克风）与通信输出（听筒/扬声器/蓝牙耳机）。
 */
public enum AiAudioRoute {
    BLUETOOTH,
    EARPIECE,
    SPEAKER,
    MUTED
}
