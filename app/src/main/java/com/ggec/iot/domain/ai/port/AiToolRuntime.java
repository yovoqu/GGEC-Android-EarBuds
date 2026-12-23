package com.ggec.iot.domain.ai.port;

import androidx.annotation.NonNull;

import com.ggec.iot.domain.ai.model.AiToolResult;
import com.ggec.iot.domain.ai.model.AiToolSpec;

import java.util.List;
import java.util.function.Consumer;

/**
 * 实时 AI 会话的 Function Calling 工具运行时端口。
 *
 * <p>解耦 AI 领域与具体设备：不同设备（如 AI 吊坠、耳机）由装配层桥接各自的工具清单与执行器。</p>
 */
public interface AiToolRuntime {

    @NonNull
    List<AiToolSpec> tools();

    void execute(@NonNull String name,
                 @NonNull String argumentsJson,
                 @NonNull Consumer<AiToolResult> callback);

    AiToolRuntime NONE = new AiToolRuntime() {
        @NonNull
        @Override
        public List<AiToolSpec> tools() {
            return List.of();
        }

        @Override
        public void execute(@NonNull String name,
                            @NonNull String argumentsJson,
                            @NonNull Consumer<AiToolResult> callback) {
            callback.accept(AiToolResult.error("No tools registered"));
        }
    };
}
