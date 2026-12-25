package com.yovo.biz_agent.model.model;

/** 单 Agent 内部不同推理阶段所需的模型角色槽位（One Agent, Multi-Model）。 */
public enum ModelRole {
    PRIMARY,
    UTILITY_FAST,
    EXTRACTION,
    EMBEDDING,
    RERANK
}
