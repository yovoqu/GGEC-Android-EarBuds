package com.yovo.biz_agent.internal.kernel.realtime;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.yovo.biz_agent.api.AgentSubscription;
import com.yovo.biz_agent.internal.port.ToolPort;
import com.yovo.biz_agent.internal.port.ToolRegistry;
import com.yovo.biz_agent.model.model.ModelCapability;
import com.yovo.biz_agent.model.tool.ApprovalResolution;
import com.yovo.biz_agent.model.tool.PendingApproval;
import com.yovo.biz_agent.model.tool.ToolBatchDispatchResult;
import com.yovo.biz_agent.model.tool.ToolCallOutput;
import com.yovo.biz_agent.model.tool.ToolCallRequest;
import com.yovo.biz_agent.model.tool.ToolHealthSnapshot;
import com.yovo.biz_agent.model.tool.ToolInvocationContext;
import com.yovo.biz_agent.model.tool.ToolInvocationState;
import com.yovo.biz_agent.model.tool.ToolOrigin;
import com.yovo.biz_agent.model.tool.ToolOutcome;
import com.yovo.biz_agent.model.tool.ToolPolicy;
import com.yovo.biz_agent.model.tool.ToolSpec;
import com.yovo.biz_agent.spi.ToolExecutor;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;

/** 仅限单测使用的轻量 {@link ToolPort} 替身，隔离外部引擎实现。 */
public final class TestToolPort implements ToolPort {

    private final ToolRegistry registry;
    private final CopyOnWriteArrayList<String> cancelledSessions = new CopyOnWriteArrayList<>();
    private final AtomicInteger executeCount = new AtomicInteger();

    public TestToolPort(@NonNull ToolRegistry registry) {
        this.registry = registry;
    }

    int executeCount() {
        return executeCount.get();
    }

    List<String> cancelledSessions() {
        return List.copyOf(cancelledSessions);
    }

    @NonNull
    @Override
    public AgentSubscription registerSourceTools(
            @NonNull String sourceOwnerId,
            @NonNull ToolOrigin origin,
            @NonNull List<ToolExecutor> tools) {
        return registry.replaceOwnerTools(sourceOwnerId, tools);
    }

    @Override
    public void detachSourceTools(@NonNull String sourceOwnerId) {
        registry.unregisterOwner(sourceOwnerId);
    }

    @NonNull
    @Override
    public AgentSubscription onToolCatalogChanged(@NonNull Runnable listener) {
        return registry.addChangeListener(listener);
    }

    @Nullable
    @Override
    public ToolSourceMapping resolveToolSource(@NonNull String exposedToolName) {
        return null;
    }

    @NonNull
    @Override
    public List<ToolSpec> listVisibleTools(
            @NonNull ToolPolicy policy,
            @NonNull List<ToolExecutor> privateTools,
            @Nullable Set<ModelCapability> modelCapabilities) {
        List<ToolExecutor> allowed = registry.resolveFor(
                policy, privateTools, modelCapabilities != null ? modelCapabilities : Set.of());
        List<ToolSpec> specs = new ArrayList<>(allowed.size());
        for (ToolExecutor exec : allowed) {
            specs.add(exec.spec());
        }
        return specs;
    }

    @Override
    public void executeBatch(
            @NonNull List<ToolCallRequest> calls,
            @NonNull ExecutionContext context,
            @NonNull Consumer<ToolBatchDispatchResult> callback) {
        throw new UnsupportedOperationException("Not used in realtime unit tests");
    }

    @Override
    public void executeSingle(
            @NonNull ToolCallRequest request,
            @NonNull ExecutionContext context,
            @NonNull Consumer<ToolCallOutput> callback) {
        executeCount.incrementAndGet();
        List<ToolExecutor> allowed = registry.resolveFor(
                context.policy(),
                context.privateTools(),
                context.modelCapabilities() != null ? context.modelCapabilities() : Set.of());
        ToolExecutor target = null;
        for (ToolExecutor exec : allowed) {
            if (exec.spec().name().equals(request.toolName())) {
                target = exec;
                break;
            }
        }
        if (target == null) {
            ToolOutcome.Failure failure = new ToolOutcome.Failure("TOOL_NOT_FOUND", request.toolName());
            callback.accept(new ToolCallOutput(
                    request.callId(), request.toolName(), ToolInvocationState.EXEC_FAILED, failure,
                    "{\"ok\":false,\"error\":\"TOOL_NOT_FOUND\"}", null, 0L, 0));
            return;
        }
        ToolInvocationContext inv = new ToolInvocationContext(
                context.traceId(),
                context.sessionId(),
                context.agentId(),
                request.callId(),
                context.activeModelRef());
        target.execute(inv, request.rawArgumentsJson(), outcome -> {
            String json = outcome instanceof ToolOutcome.Respond r
                    ? r.resultJson()
                    : (outcome instanceof ToolOutcome.Silence s ? s.resultJson() : "{}");
            ToolInvocationState st = outcome instanceof ToolOutcome.Failure
                    ? ToolInvocationState.EXEC_FAILED
                    : ToolInvocationState.SUCCEEDED;
            callback.accept(new ToolCallOutput(
                    request.callId(), request.toolName(), st, outcome, json, null, 0L, 0));
        });
    }

    @Override
    public boolean resolveApproval(
            @NonNull ApprovalResolution resolution,
            @Nullable Consumer<ToolCallOutput> onResolved) {
        return false;
    }

    @NonNull
    @Override
    public List<PendingApproval> listPendingApprovals() {
        return List.of();
    }

    @NonNull
    @Override
    public List<PendingApproval> listPendingApprovals(@NonNull String sessionId) {
        return List.of();
    }

    @Override
    public void clearSessionPolicies(@NonNull String sessionId) {
    }

    @NonNull
    @Override
    public List<ToolHealthSnapshot> getHealthSnapshots() {
        return List.of();
    }

    @Override
    public int cancelPendingForSession(@NonNull String sessionId) {
        cancelledSessions.add(sessionId);
        return 0;
    }
}
