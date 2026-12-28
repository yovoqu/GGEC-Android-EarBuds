package com.yovo.biz_agent.model.workflow;

import androidx.annotation.NonNull;

import java.util.Map;
import java.util.Objects;

/** Saga 补偿栈记录：节点成功执行且声明补偿器时压栈，用于下游失败时逆序回滚及跨重启持久化恢复。 */
public record CompensationRecord(
        @NonNull String nodeId,
        int superstep,
        @NonNull Map<String, Object> nodeOutputPatch,
        long completedAtMs) {

    public CompensationRecord {
        Objects.requireNonNull(nodeId, "nodeId");
        if (nodeId.isBlank()) {
            throw new IllegalArgumentException("nodeId must not be blank");
        }
        nodeOutputPatch = WorkflowStateCollections.deepUnmodifiableMap(
                Objects.requireNonNull(nodeOutputPatch, "nodeOutputPatch"));
    }
}
