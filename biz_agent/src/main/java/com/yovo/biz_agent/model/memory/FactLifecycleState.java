package com.yovo.biz_agent.model.memory;

import androidx.annotation.NonNull;

/**
 * 双时态语义事实的完整生命周期状态（Zep / Graphiti 风格非破坏性演进）。
 */
public enum FactLifecycleState {
    /** 刚从对话/工具/Sleep-Time 抽取的待校验候选事实，尚未提交至活跃记忆库。 */
    CANDIDATE,
    /** 当前有效且参与默认召回的事实。 */
    ACTIVE,
    /** 已被同槽位新事实非破坏性替代的历史事实（保留用于时间点回溯与审计）。 */
    SUPERSEDED,
    /** 已过显式 TTL 或长期零访问归档的事实（可被重新提及唤醒）。 */
    EXPIRED,
    /** 用户显式要求遗忘（Right-to-be-Forgotten）并已从索引摘除的事实。 */
    FORGOTTEN;

    @NonNull
    public MemoryStatus toMemoryStatus() {
        return switch (this) {
            case CANDIDATE, ACTIVE -> MemoryStatus.ACTIVE;
            case SUPERSEDED -> MemoryStatus.SUPERSEDED;
            case EXPIRED -> MemoryStatus.ARCHIVED;
            case FORGOTTEN -> MemoryStatus.DELETED;
        };
    }

    @NonNull
    public static FactLifecycleState fromMemoryStatus(@NonNull MemoryStatus status) {
        return switch (status) {
            case ACTIVE -> ACTIVE;
            case SUPERSEDED -> SUPERSEDED;
            case ARCHIVED -> EXPIRED;
            case DELETED -> FORGOTTEN;
        };
    }
}
