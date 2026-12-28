package com.ggec.iot.domain.ai.model;

/**
 * 模型规格中类别之外的关键能力标签（供策略排序、能力路由与界面简洁标签展示）。
 * 类别本身在 {@link AiModelCategory}，不在这里再编一档。
 */
public enum AiModelFeature {

    /** 视觉图像理解。 */
    VISION,

    /** 深度思考 / 推理。 */
    REASONING,

    /** 函数 / 工具调用（Function Calling）。 */
    TOOLS,

    /** 原生全双工实时语音（端到端流式插话，通常不支持视觉或工具）。 */
    NATIVE_FULL_DUPLEX
}
