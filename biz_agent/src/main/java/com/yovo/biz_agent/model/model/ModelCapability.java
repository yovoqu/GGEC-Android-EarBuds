package com.yovo.biz_agent.model.model;

/** AI 模型能力标签（Agent 仅声明能力需求，彻底解耦厂商与模型 ID）。 */
public enum ModelCapability {
    TEXT_STREAM,
    REASONING,
    VISION_IMAGE,
    AUDIO_BIDI,
    TOOL_CALLING,
    SEMANTIC_VAD,
    PER_TURN_INSTRUCTION_OVERRIDE,
    /** 原生连续全双工实时音频流（不依赖客户端手工 commit/cancel 轮次切换）。 */
    NATIVE_FULL_DUPLEX,
    /** 实时语音通道支持客户端异步委派（将工具/多模态/深度推理交由宿主 Agent Harness 执行）。 */
    CLIENT_DELEGATION,
    /** 实时语音通道支持运行期增量上下文注入（静默 thinking / 口语 commentary / 动态 instructions）。 */
    LIVE_CONTEXT_INJECTION,
    JSON_SCHEMA,
    LONG_CONTEXT,
    EMBEDDING,
    RERANK,
    ASR
}
