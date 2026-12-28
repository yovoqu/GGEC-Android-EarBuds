package com.yovo.biz_agent.model.model;

/** 单 Agent 内部不同推理阶段所需的模型角色槽位（One Agent, Multi-Model / System 1 + System 2）。 */
public enum ModelRole {
    /** System 1 主交互脑（Realtime 实时流或文本主模型） */
    PRIMARY,
    /** System 2 深度推理与多步规划脑（供 DualBrainCoordinator 异步委派） */
    REASONER,
    /** 轻量快速辅助脑（摘要压缩、意图分类） */
    UTILITY_FAST,
    /** 结构化信息抽取 */
    EXTRACTION,
    /** 向量嵌入 */
    EMBEDDING,
    /** 检索重排 */
    RERANK
}
