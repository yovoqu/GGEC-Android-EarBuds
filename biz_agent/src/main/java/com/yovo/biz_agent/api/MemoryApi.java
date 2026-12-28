package com.yovo.biz_agent.api;

import androidx.annotation.NonNull;

import com.yovo.biz_agent.model.memory.CoreMemoryBlock;
import com.yovo.biz_agent.model.memory.MemoryBackendMode;
import com.yovo.biz_agent.model.memory.MemoryHit;
import com.yovo.biz_agent.model.memory.MemoryQuery;

import java.util.List;

/**
 * 面向宿主的高层记忆治理接口（三层文档记忆：Core SOUL/USER + Working + Archival MEMORY.md）。
 */
public interface MemoryApi {

    @NonNull
    MemoryBackendMode mode();

    boolean isEnabled();

    void setEnabled(boolean enabled);

    @NonNull
    List<MemoryHit> search(@NonNull MemoryQuery query);

    /** 双时态历史时间点回溯检索（查询在 {@code asOfTimestampMs} 彼时生效的记忆事实）。 */
    @NonNull
    default List<MemoryHit> searchAsOf(@NonNull MemoryQuery query, long asOfTimestampMs) {
        return search(query.withAsOfTimestampMs(asOfTimestampMs));
    }

    /** 按主题或实体执行级联遗忘（覆盖活跃/历史事实与知识图谱边），返回清理总数。 */
    default int forgetByTopic(@NonNull String topic) {
        return 0;
    }

    /** 在宿主空闲/充电/切后台时主动触发一轮异步 Sleep-Time 记忆巩固。 */
    default void triggerSleepConsolidation() {
    }

    @NonNull
    default List<CoreMemoryBlock> listCoreBlocks() {
        return List.of();
    }

    default void updateCoreBlock(@NonNull String key, @NonNull String content) {
    }

    default void appendCoreBlock(@NonNull String key, @NonNull String addition) {
    }

    @NonNull
    default String loadRules() {
        return "";
    }

    default void saveRules(@NonNull String rulesMarkdown) {
    }

    void compact();

    @NonNull
    String exportMarkdownReport();
}
