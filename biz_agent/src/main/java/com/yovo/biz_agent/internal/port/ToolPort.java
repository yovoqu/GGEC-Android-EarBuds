package com.yovo.biz_agent.internal.port;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.yovo.biz_agent.api.AgentSubscription;
import com.yovo.biz_agent.model.model.ModelCapability;
import com.yovo.biz_agent.model.tool.ApprovalResolution;
import com.yovo.biz_agent.model.tool.PendingApproval;
import com.yovo.biz_agent.model.tool.ToolBatchDispatchResult;
import com.yovo.biz_agent.model.tool.ToolCallOutput;
import com.yovo.biz_agent.model.tool.ToolCallRequest;
import com.yovo.biz_agent.model.tool.ToolHealthSnapshot;
import com.yovo.biz_agent.model.tool.ToolOrigin;
import com.yovo.biz_agent.model.tool.ToolPolicy;
import com.yovo.biz_agent.model.tool.ToolSpec;
import com.yovo.biz_agent.spi.ToolExecutor;

import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

/**
 * Tool Engine 05 统一能力端口：
 * <ul>
 *   <li>多源工具统一接入（Built-in / Plugin / Host Endpoint / MCP Adapter 全部通过同一入口接入并经过防冲突命名解析）；</li>
 *   <li>四维策略可见性过滤与零信任风险底线校验；</li>
 *   <li>因果保序读写批次调度与单次工具五段治理流水线执行；</li>
 *   <li>HITL 人工审批队列管理、会话级策略缓存与工具健康熔断诊断。</li>
 * </ul>
 */
public interface ToolPort {

    /**
     * 工具调用执行上下文（携带链路标识、策略边界、Agent 私有工具、模型能力集、输出护栏、只读沙箱与取消信号）。
     */
    record ExecutionContext(
            @NonNull String traceId,
            @NonNull String runId,
            @NonNull String sessionId,
            @NonNull String agentId,
            @Nullable String activeModelRef,
            @NonNull ToolPolicy policy,
            @NonNull List<ToolExecutor> privateTools,
            @Nullable Set<ModelCapability> modelCapabilities,
            @NonNull List<String> outputGuardrailIds,
            @NonNull BooleanSupplier cancelled,
            boolean readOnlyMode) {

        public ExecutionContext {
            Objects.requireNonNull(traceId, "traceId");
            Objects.requireNonNull(runId, "runId");
            Objects.requireNonNull(sessionId, "sessionId");
            Objects.requireNonNull(agentId, "agentId");
            Objects.requireNonNull(policy, "policy");
            privateTools = List.copyOf(Objects.requireNonNull(privateTools, "privateTools"));
            modelCapabilities = modelCapabilities == null ? null : Set.copyOf(modelCapabilities);
            outputGuardrailIds = List.copyOf(Objects.requireNonNull(outputGuardrailIds, "outputGuardrailIds"));
            cancelled = cancelled == null ? () -> false : cancelled;
        }

        public ExecutionContext(
                @NonNull String traceId,
                @NonNull String runId,
                @NonNull String sessionId,
                @NonNull String agentId,
                @Nullable String activeModelRef,
                @NonNull ToolPolicy policy,
                @NonNull List<ToolExecutor> privateTools,
                @Nullable Set<ModelCapability> modelCapabilities,
                @NonNull List<String> outputGuardrailIds,
                @NonNull BooleanSupplier cancelled) {
            this(traceId, runId, sessionId, agentId, activeModelRef, policy, privateTools,
                    modelCapabilities, outputGuardrailIds, cancelled, false);
        }

        public boolean isCancelled() {
            return cancelled.getAsBoolean();
        }
    }

    /**
     * 规范化工具命名与来源反查映射（用于诊断、审计与外部源路由）。
     */
    record ToolSourceMapping(
            @NonNull String exposedToolName,
            @NonNull String sourceOwnerId,
            @NonNull ToolOrigin origin,
            @NonNull String originalToolName) {

        public ToolSourceMapping {
            Objects.requireNonNull(exposedToolName, "exposedToolName");
            Objects.requireNonNull(sourceOwnerId, "sourceOwnerId");
            Objects.requireNonNull(origin, "origin");
            Objects.requireNonNull(originalToolName, "originalToolName");
        }
    }

    /**
     * 统一多源工具接入入口（Built-in / Plugin / Host Endpoint / MCP Adapter 共用）。
     * <p>
     * 所有接入工具自动经过 {@code ToolNamespaceResolver} 施加防冲突规范化命名，
     * 并强制绑定其真实的 {@link ToolOrigin}，确保进入统一五段治理流水线而无任何旁路。
     */
    @NonNull
    AgentSubscription registerSourceTools(
            @NonNull String sourceOwnerId,
            @NonNull ToolOrigin origin,
            @NonNull List<ToolExecutor> tools);

    /**
     * 注销指定来源的所有已注册工具并清理其命名空间映射。
     */
    void detachSourceTools(@NonNull String sourceOwnerId);

    /**
     * 订阅工具目录变更事件（新增/替换/注销任意工具源时触发）。
     */
    @NonNull
    AgentSubscription onToolCatalogChanged(@NonNull Runnable listener);

    /**
     * 按对外暴露的规范化工具名反查其原始来源与原始工具名。
     */
    @Nullable
    ToolSourceMapping resolveToolSource(@NonNull String exposedToolName);

    /**
     * 将模型返回的原始或未加前缀的工具名解析为已注册的唯一规范化暴露名称（若无唯一匹配则原样返回），
     * 确保持久化历史中 {@code ToolInvocation.name} 与 {@code ToolOutput.name} 严格一致。
     */
    @NonNull
    default String resolveCanonicalToolName(@NonNull String requestedToolName) {
        return requestedToolName;
    }

    /**
     * 按 Agent 工具策略、私有工具与当前模型能力集计算可见工具规格列表（应用零信任有效风险过滤）。
     */
    @NonNull
    List<ToolSpec> listVisibleTools(
            @NonNull ToolPolicy policy,
            @NonNull List<ToolExecutor> privateTools,
            @Nullable Set<ModelCapability> modelCapabilities);

    @NonNull
    default List<ToolSpec> listVisibleTools(
            @NonNull ToolPolicy policy,
            @NonNull List<ToolExecutor> privateTools) {
        return listVisibleTools(policy, privateTools, null);
    }

    /**
     * 因果保序批次执行：连续只读工具在并发上限内并行，写/变更工具充当严格串行屏障；
     * 若命中 HITL 高危策略则挂起并返回 {@link ToolBatchDispatchResult.SuspendedForApproval}。
     */
    void executeBatch(
            @NonNull List<ToolCallRequest> calls,
            @NonNull ExecutionContext context,
            @NonNull Consumer<ToolBatchDispatchResult> callback);

    /**
     * 单次工具调用执行（完整经过 5 段治理流水线；若命中 HITL 则等待审批或超时自动拒签后回调）。
     */
    void executeSingle(
            @NonNull ToolCallRequest request,
            @NonNull ExecutionContext context,
            @NonNull Consumer<ToolCallOutput> callback);

    /**
     * 提交人工审批裁决（支持 ALLOW_ONCE / ALLOW_SESSION / DENY_ONCE / DENY_ALWAYS / 参数修订）。
     *
     * @return 若票据存在且成功受理则返回 {@code true}，若不存在或已失效则返回 {@code false}
     */
    default boolean resolveApproval(@NonNull ApprovalResolution resolution) {
        return resolveApproval(resolution, null);
    }

    /**
     * 提交人工审批裁决，并可选接收恢复执行后的最终 {@link ToolCallOutput}。
     */
    boolean resolveApproval(
            @NonNull ApprovalResolution resolution,
            @Nullable Consumer<ToolCallOutput> onResolved);

    /**
     * 查询当前所有未决 HITL 审批票据（自动剔除并拒签已超时票据）。
     */
    @NonNull
    List<PendingApproval> listPendingApprovals();

    /**
     * 按会话过滤查询未决 HITL 审批票据。
     */
    @NonNull
    List<PendingApproval> listPendingApprovals(@NonNull String sessionId);

    /**
     * 清除指定会话的 HITL 策略记忆缓存（ALLOW_SESSION / DENY_ALWAYS）。
     */
    void clearSessionPolicies(@NonNull String sessionId);

    /**
     * 导出所有已追踪工具的熔断器状态与失败率健康度快照。
     */
    @NonNull
    List<ToolHealthSnapshot> getHealthSnapshots();

    /**
     * 取消指定会话下所有挂起等待审批的工具调用，返回被取消的票据数量。
     */
    int cancelPendingForSession(@NonNull String sessionId);

    /**
     * 取消指定运行批次（runId）下所有挂起等待审批的工具调用，返回被取消的票据数量。
     */
    default int cancelPendingForRun(@NonNull String runId) {
        return 0;
    }

    /**
     * 审批票据异步终态监听器（涵盖到期自动拒签、运行/会话撤销与显式裁决，保障批次挂起调用方及时收敛）。
     */
    interface TicketResolutionListener {
        void onTicketTerminated(
                @NonNull PendingApproval approval,
                @NonNull ApprovalResolution resolution,
                @NonNull ToolCallOutput output);
    }

    /**
     * 注册审批票据终态监听器（默认空实现以保持最小端口实现简洁）。
     */
    default void setTicketResolutionListener(@Nullable TicketResolutionListener listener) {
    }
}
