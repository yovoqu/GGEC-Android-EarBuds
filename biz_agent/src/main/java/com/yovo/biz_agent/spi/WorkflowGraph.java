package com.yovo.biz_agent.spi;

import androidx.annotation.NonNull;

import com.yovo.biz_agent.api.MemoryApi;
import com.yovo.biz_agent.model.memory.MemoryEpisode;
import com.yovo.biz_agent.model.memory.MemoryFact;

import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * LangGraph 风格确定性有向状态图工作流 SPI 契约（纯公开/SPI 边界，绝不暴露 internal 端口）。
 */
public interface WorkflowGraph {

    @NonNull
    String startNodeId();

    @NonNull
    Node findNode(@NonNull String nodeId);

    interface Node {
        @NonNull
        String id();

        @NonNull
        StepResult execute(@NonNull Map<String, Object> state, @NonNull WorkflowContext context);
    }

    interface WorkflowContext {
        @NonNull
        String runId();

        @NonNull
        String traceId();

        long nowMs();

        @NonNull
        MemoryApi memory();

        @NonNull
        List<MemoryEpisode> recentEpisodes(int limit);

        void upsertMemoryFact(@NonNull MemoryFact fact);

        void logInfo(@NonNull String message);
    }

    sealed interface StepResult {
        record Next(@NonNull String nextNodeId, @NonNull Map<String, Object> stateDelta) implements StepResult {
            public Next {
                Objects.requireNonNull(nextNodeId, "nextNodeId");
                stateDelta = Map.copyOf(Objects.requireNonNull(stateDelta, "stateDelta"));
            }
        }

        record Complete(@NonNull Map<String, Object> outputs) implements StepResult {
            public Complete {
                outputs = Map.copyOf(Objects.requireNonNull(outputs, "outputs"));
            }
        }

        record AwaitApproval(@NonNull String approvalSummary, @NonNull String resumeNodeId,
                             @NonNull Map<String, Object> stateDelta) implements StepResult {
            public AwaitApproval {
                Objects.requireNonNull(approvalSummary, "approvalSummary");
                Objects.requireNonNull(resumeNodeId, "resumeNodeId");
                stateDelta = Map.copyOf(Objects.requireNonNull(stateDelta, "stateDelta"));
            }
        }

        record Fail(@NonNull String reason) implements StepResult {
            public Fail {
                Objects.requireNonNull(reason, "reason");
            }
        }
    }
}
