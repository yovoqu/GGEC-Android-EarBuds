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
    JSON_SCHEMA,
    LONG_CONTEXT,
    EMBEDDING,
    RERANK,
    ASR
}
