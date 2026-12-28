package com.yovo.biz_agent.internal.port;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.yovo.biz_agent.model.memory.CoreMemoryBlock;
import com.yovo.biz_agent.model.memory.MemoryBackendMode;
import com.yovo.biz_agent.model.memory.MemoryCategory;
import com.yovo.biz_agent.model.memory.MemoryEpisode;
import com.yovo.biz_agent.model.memory.MemoryFact;
import com.yovo.biz_agent.model.memory.MemoryHit;
import com.yovo.biz_agent.model.memory.MemoryQuery;
import com.yovo.biz_agent.model.memory.MemoryScope;

import java.util.List;

/** 面向 Agent、上下文装配器与未来记忆管理 UI 的统一记忆门面。 */
public interface MemoryService {

    @NonNull
    MemoryBackendMode mode();

    boolean isEnabled();

    void setEnabled(boolean enabled);

    @NonNull
    String loadRules();

    void saveRules(@NonNull String rulesMarkdown);

    String CORE_KEY_SOUL = "SOUL";
    String CORE_KEY_USER = "USER";
    String CORE_KEY_ACTIVE_CONTEXT = "ACTIVE_CONTEXT";

    @NonNull
    List<CoreMemoryBlock> listCoreBlocks();

    void updateCoreBlock(@NonNull String key, @NonNull String content, int maxChars);

    /** Letta/MemGPT 风格增量追加核心记忆块（超出 maxChars 自动裁剪保留最新内容）。 */
    default void appendCoreBlock(@NonNull String key, @NonNull String addition, int maxChars) {
        updateCoreBlock(key, addition, maxChars);
    }

    void recordEpisode(@NonNull MemoryEpisode episode);

    @NonNull
    MemoryFact saveFact(
            @NonNull MemoryScope scope,
            @NonNull MemoryCategory category,
            @NonNull String title,
            @NonNull String content,
            @NonNull List<String> tags,
            @NonNull List<String> links,
            double importance,
            @Nullable String sourceEpisodeId);

    @NonNull
    List<MemoryHit> retrieve(@NonNull MemoryQuery query);

    @NonNull
    default List<MemoryHit> retrieveAsOf(@NonNull MemoryQuery query, long asOfTimestampMs) {
        return retrieve(query.withAsOfTimestampMs(asOfTimestampMs));
    }

    default int forgetFactsByTopic(@NonNull String topic) {
        return 0;
    }

    default void attachEmbeddingPort(@Nullable EmbeddingPort embeddingPort) {
    }

    @NonNull
    List<MemoryEpisode> recentEpisodes(int limit);

    void upsertFact(@NonNull MemoryFact fact);

    @NonNull
    String exportMarkdownReport();

    @NonNull
    List<MemoryFact> listActiveFacts(@Nullable MemoryScope scope);

    void deleteFact(@NonNull String factId);

    void compact();

    void clearAll();
}
