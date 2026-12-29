package com.yovo.biz_agent.internal.kernel.core;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.yovo.biz_agent.model.run.RunCheckpoint;

import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Agent Run 暂停检查点持久化存储契约（纯 Java 21）。
 */
public interface RunCheckpointStore {

    void save(@NonNull RunCheckpoint checkpoint);

    @Nullable
    RunCheckpoint load(@NonNull String runId);

    void delete(@NonNull String runId);

    @NonNull
    List<RunCheckpoint> listAll();

    /** 内存检查点存储（用于无磁盘根目录或确定性单测）。 */
    @NonNull
    static RunCheckpointStore inMemory() {
        return new InMemoryRunCheckpointStore();
    }

    final class InMemoryRunCheckpointStore implements RunCheckpointStore {
        private final Map<String, RunCheckpoint> checkpoints = new ConcurrentHashMap<>();

        @Override
        public void save(@NonNull RunCheckpoint checkpoint) {
            Objects.requireNonNull(checkpoint, "checkpoint");
            checkpoints.put(checkpoint.runId(), checkpoint);
        }

        @Nullable
        @Override
        public RunCheckpoint load(@NonNull String runId) {
            return checkpoints.get(Objects.requireNonNull(runId, "runId"));
        }

        @Override
        public void delete(@NonNull String runId) {
            checkpoints.remove(Objects.requireNonNull(runId, "runId"));
        }

        @NonNull
        @Override
        public List<RunCheckpoint> listAll() {
            return List.copyOf(checkpoints.values());
        }
    }
}
