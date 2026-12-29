package com.yovo.biz_agent.internal.kernel.memory;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.yovo.biz_agent.model.memory.KnowledgeRelation;
import com.yovo.biz_agent.model.memory.MemoryFact;
import com.yovo.biz_agent.model.memory.MemoryScope;

import java.util.List;

/**
 * 内部双时态扩展存储能力契约（由 DocumentVaultMemoryEngine 与 SqliteHybridMemoryEngine 共同实现），
 * 在不修改外部 {@link com.yovo.biz_agent.internal.port.MemoryStore} 接口的前提下支持历史事实遍历、
 * 双时态图谱邻域回溯、巩固水位线持久化与按主题级联遗忘。
 */
public interface BiTemporalFactStore {

    @NonNull
    List<MemoryFact> listAllFacts(@Nullable MemoryScope scopeFilter);

    int removeRelationsMatching(@NonNull String topic);

    /** 查询实体在指定历史时间点有效的知识图谱边（{@code asOfTimestampMs == null} 时等价当前活跃边）。 */
    @NonNull
    default List<KnowledgeRelation> findNeighborsAsOf(
            @NonNull String entityName,
            @Nullable Long asOfTimestampMs) {
        return List.of();
    }

    /** 读取持久化的 Sleep-Time 巩固水位线时间戳（毫秒）；无记录时返回 0。 */
    default long loadConsolidationWatermarkMs() {
        return 0L;
    }

    /** 单调持久化 Sleep-Time 巩固水位线时间戳（毫秒）。 */
    default void saveConsolidationWatermarkMs(long watermarkTimestampMs) {
    }
}
