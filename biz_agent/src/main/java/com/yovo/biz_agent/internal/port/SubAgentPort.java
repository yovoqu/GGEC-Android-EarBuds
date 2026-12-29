package com.yovo.biz_agent.internal.port;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.yovo.biz_agent.api.AgentSubscription;
import com.yovo.biz_agent.model.run.AgentRunState;
import com.yovo.biz_agent.model.session.AgentError;
import com.yovo.biz_agent.model.session.AgentUsage;
import com.yovo.biz_agent.spi.SubAgentSpec;

import java.util.Objects;
import java.util.concurrent.CompletableFuture;

/**
 * Sub-Agent 隔离上下文委派端口（隔离调用方与子代理执行内核实现）。
 */
public interface SubAgentPort {

    /**
     * 结构化并发取消树节点端口视图（由 {@code CancellationScope} 直接实现，避免 internal.port 反向依赖内核实现）。
     */
    interface CancellationNode {
        boolean isCancelled();

        @Nullable
        String cancellationReason();

        @NonNull
        AgentSubscription registerCancelable(@NonNull Runnable cancelAction);
    }

    /** Sub-Agent 子任务收敛结果（仅回传压缩摘要与用量，不污染父会话上下文）。 */
    record SubAgentResult(
            @NonNull String childRunId,
            @NonNull String subAgentId,
            @NonNull String targetAgentId,
            @NonNull AgentRunState finalState,
            @NonNull String summaryText,
            @NonNull AgentUsage usage,
            @Nullable AgentError error,
            long durationMs) {

        public SubAgentResult {
            Objects.requireNonNull(childRunId, "childRunId");
            Objects.requireNonNull(subAgentId, "subAgentId");
            Objects.requireNonNull(targetAgentId, "targetAgentId");
            Objects.requireNonNull(finalState, "finalState");
            Objects.requireNonNull(summaryText, "summaryText");
            if (!finalState.isTerminal()) {
                throw new IllegalArgumentException("SubAgentResult.finalState must be terminal: " + finalState);
            }
            usage = usage == null ? AgentUsage.EMPTY : usage;
            durationMs = Math.max(0L, durationMs);
        }

        public boolean isSuccess() {
            return finalState == AgentRunState.COMPLETED;
        }
    }

    @NonNull
    CompletableFuture<SubAgentResult> delegate(
            @NonNull String parentRunId,
            @Nullable CancellationNode parentScope,
            @NonNull SubAgentSpec spec,
            @NonNull String taskBrief,
            @Nullable String sharedExcerpt);

    /** 带显式跨线程嵌套深度传递的子代理委派重载（避免 ThreadLocal 在跨线程池调度下失效）。 */
    @NonNull
    default CompletableFuture<SubAgentResult> delegate(
            @NonNull String parentRunId,
            @Nullable CancellationNode parentScope,
            @NonNull SubAgentSpec spec,
            @NonNull String taskBrief,
            @Nullable String sharedExcerpt,
            int depth) {
        return delegate(parentRunId, parentScope, spec, taskBrief, sharedExcerpt);
    }
}
