package com.yovo.biz_agent.internal.kernel.memory;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.yovo.biz_agent.model.memory.MemoryFact;
import com.yovo.biz_agent.model.memory.MemoryScope;

import java.util.List;

/**
 * 内部双时态扩展存储能力契约（由 DocumentVaultMemoryEngine 与 SqliteHybridMemoryEngine 共同实现），
 * 在不修改外部 {@link com.yovo.biz_agent.internal.port.MemoryStore} 接口的前提下支持历史事实遍历与按主题级联遗忘。
 */
public interface BiTemporalFactStore {

    @NonNull
    List<MemoryFact> listAllFacts(@Nullable MemoryScope scopeFilter);

    int removeRelationsMatching(@NonNull String topic);
}
