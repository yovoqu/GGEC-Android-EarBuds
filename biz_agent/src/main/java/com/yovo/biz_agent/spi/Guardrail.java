package com.yovo.biz_agent.spi;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.util.Objects;

/** 前置/后置安全护栏契约（支持阻断、放行与脱敏改写）。 */
public interface Guardrail {

    @NonNull
    String id();

    @NonNull
    Result evaluate(@NonNull Context context);

    record Context(
            @NonNull Phase phase,
            @NonNull String agentId,
            @Nullable String sessionId,
            @NonNull String textContent,
            boolean globalEnabled,
            boolean networkAvailable) {
        public Context {
            Objects.requireNonNull(phase, "phase");
            Objects.requireNonNull(agentId, "agentId");
            Objects.requireNonNull(textContent, "textContent");
        }
    }

    enum Phase {
        INPUT,
        OUTPUT,
        TOOL_INPUT,
        TOOL_OUTPUT
    }

    sealed interface Result {
        record Allow(@Nullable String sanitizedText) implements Result {
            public static final Allow PASS = new Allow(null);
        }

        record Block(@NonNull String code, @NonNull String reason) implements Result {
            public Block {
                Objects.requireNonNull(code, "code");
                Objects.requireNonNull(reason, "reason");
            }
        }
    }
}
