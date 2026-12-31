package com.ggec.iot.domain.ai.model;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.util.Optional;

/**
 * Agent 中间工具调用过程的展示档位（原始 JSON 参数与结果默认封装，不向用户裸露）：
 * <ul>
 *   <li>{@link #DEFAULT}：默认简略模式，单轮或多轮连续工具调用统一合并为单一简洁状态提示（如“工具调用中…”）；</li>
 *   <li>{@link #DETAILED}：详细模式，逐轮展示每一轮具体调用了什么工具动作及其执行状态。</li>
 * </ul>
 */
public enum AiProcessDisplayMode {
    DEFAULT("default"),
    DETAILED("detailed");

    private final String id;

    AiProcessDisplayMode(@NonNull String id) {
        this.id = id;
    }

    @NonNull
    public String id() {
        return id;
    }

    @NonNull
    public static AiProcessDisplayMode defaultMode() {
        return DEFAULT;
    }

    @NonNull
    public static Optional<AiProcessDisplayMode> fromId(@Nullable String id) {
        if (id == null) {
            return Optional.empty();
        }
        for (AiProcessDisplayMode mode : values()) {
            if (mode.id.equals(id)) {
                return Optional.of(mode);
            }
        }
        return Optional.empty();
    }
}
