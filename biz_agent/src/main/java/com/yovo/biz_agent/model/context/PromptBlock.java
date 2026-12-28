package com.yovo.biz_agent.model.context;

import androidx.annotation.NonNull;

import java.util.Objects;

/**
 * 带缓存分区与断点标记的结构化 System Prompt 块。
 * 下游模型网关据此为 Anthropic 精准挂载 {@code cache_control}，并为 OpenAI / Gemini 保持严格前缀稳定。
 */
public record PromptBlock(
        @NonNull String blockId,
        @NonNull PromptZone zone,
        boolean cacheBreakpoint,
        @NonNull String text) {

    public PromptBlock {
        Objects.requireNonNull(blockId, "blockId");
        Objects.requireNonNull(zone, "zone");
        Objects.requireNonNull(text, "text");
    }
}
