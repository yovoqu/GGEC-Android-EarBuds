package com.yovo.biz_agent.internal.port;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.util.Map;

/** WorkflowRunner 节点断点持久化端口（LangGraph Checkpointer）。 */
public interface CheckpointStore {

    record Checkpoint(
            @NonNull String runId,
            @NonNull String agentId,
            @NonNull String nextNodeId,
            @NonNull Map<String, String> stateJsonValues,
            long updatedAtMs) {
    }

    void save(@NonNull Checkpoint checkpoint);

    @Nullable
    Checkpoint load(@NonNull String runId);

    void delete(@NonNull String runId);
}
