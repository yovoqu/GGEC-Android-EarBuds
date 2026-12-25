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
