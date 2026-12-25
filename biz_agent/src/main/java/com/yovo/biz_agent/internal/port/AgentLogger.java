package com.yovo.biz_agent.internal.port;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

/** 纯 Java 单一日志端口（隔离 Android Log 与 YoLog）。 */
public interface AgentLogger {

    AgentLogger SILENT = new AgentLogger() {
        @Override
        public void d(@NonNull String tag, @NonNull String message) {
        }

        @Override
        public void i(@NonNull String tag, @NonNull String message) {
        }

        @Override
        public void w(@NonNull String tag, @NonNull String message) {
        }

        @Override
        public void e(@NonNull String tag, @NonNull String message, @Nullable Throwable error) {
        }
    };

    void d(@NonNull String tag, @NonNull String message);

    void i(@NonNull String tag, @NonNull String message);

    void w(@NonNull String tag, @NonNull String message);

    void e(@NonNull String tag, @NonNull String message, @Nullable Throwable error);
}
