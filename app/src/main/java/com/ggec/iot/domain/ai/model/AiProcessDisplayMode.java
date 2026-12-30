package com.ggec.iot.domain.ai.model;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.util.Optional;

/**
 * Agent 中间工具调用工作流的展示档位：
 * <ul>
 *   <li>{@link #DEFAULT}：默认简洁模式，仅展示单行语义步骤胶囊（可点击单条按需展开）；</li>
 *   <li>{@link #DETAILED}：详细工作流模式，默认展开工具来源、阶段、入参、结果与耗时。</li>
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
