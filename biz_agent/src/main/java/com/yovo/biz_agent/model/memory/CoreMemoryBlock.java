package com.yovo.biz_agent.model.memory;

import androidx.annotation.NonNull;

import java.util.Objects;

/** Letta 风格可编辑核心内存块（置顶注入上下文，受硬字符上限保护）。 */
public record CoreMemoryBlock(
        @NonNull String key,
        @NonNull String content,
        int maxChars,
        long updatedAtMs) {

    public CoreMemoryBlock {
        Objects.requireNonNull(key, "key");
        Objects.requireNonNull(content, "content");
        maxChars = Math.max(64, maxChars);
        if (content.length() > maxChars) {
            content = content.substring(0, maxChars);
        }
    }
}
