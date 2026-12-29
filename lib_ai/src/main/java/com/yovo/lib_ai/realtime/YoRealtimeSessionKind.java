package com.yovo.lib_ai.realtime;

/**
 * 实时语音会话底层架构类型（严格区分轮次/VAD 实时协议与连续全双工 Live 协议）。
 */
public enum YoRealtimeSessionKind {
    /** 显式轮次与 VAD 控制的多模态实时会话（OpenAI Realtime GA/Beta、Qwen Omni Realtime、Gemini Live）。 */
    TURN_BASED_REALTIME,
    /** 原生连续全双工 + 后端委派实时语音会话（OpenAI GPT-Live {@code /v1/live/sessions}）。 */
    FULL_DUPLEX_LIVE
}
