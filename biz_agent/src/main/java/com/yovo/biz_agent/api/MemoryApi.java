package com.yovo.biz_agent.api;

import androidx.annotation.NonNull;

import com.yovo.biz_agent.model.memory.MemoryBackendMode;
import com.yovo.biz_agent.model.memory.MemoryHit;
import com.yovo.biz_agent.model.memory.MemoryQuery;

import java.util.List;

/**
 * 面向宿主的高层记忆治理接口（严禁暴露底层 Vault/SQLite 存储细节）。
 */
public interface MemoryApi {

    @NonNull
    MemoryBackendMode mode();

    boolean isEnabled();

    void setEnabled(boolean enabled);

    @NonNull
    List<MemoryHit> search(@NonNull MemoryQuery query);

    void compact();

    @NonNull
    String exportMarkdownReport();
}
