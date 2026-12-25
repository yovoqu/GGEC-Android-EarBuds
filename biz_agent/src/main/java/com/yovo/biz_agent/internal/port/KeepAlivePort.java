package com.yovo.biz_agent.internal.port;

import androidx.annotation.NonNull;

/** 引用计数保活租约端口（隔离 Android ForegroundService）。 */
public interface KeepAlivePort {

    KeepAlivePort NO_OP = new KeepAlivePort() {
        @Override
        public void acquire(@NonNull String leaseId, @NonNull String statusSummary, boolean usesLocalMicrophone) {
        }

        @Override
        public void update(@NonNull String leaseId, @NonNull String statusSummary) {
        }

        @Override
        public void release(@NonNull String leaseId) {
        }
    };

    void acquire(@NonNull String leaseId, @NonNull String statusSummary, boolean usesLocalMicrophone);

    void update(@NonNull String leaseId, @NonNull String statusSummary);

    void release(@NonNull String leaseId);
}
