package com.yovo.biz_agent.model.media;

/** 抽象音频输出通道属性（零硬件/蓝牙术语）。 */
public enum AudioOutputProfile {
    /** 媒体高音质播报通道（适合只读音频流输入场景）。 */
    MEDIA_STREAM,
    /** 双向语音通信通道（适合本机回声消除通信场景）。 */
    VOICE_COMMUNICATION
}
