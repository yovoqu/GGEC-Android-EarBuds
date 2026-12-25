package com.yovo.biz_agent.model.memory;

/** 记忆条目生命周期状态（支持 Mem0 冲突消解与可审计历史）。 */
public enum MemoryStatus {
    ACTIVE,
    SUPERSEDED,
    ARCHIVED,
    DELETED
}
