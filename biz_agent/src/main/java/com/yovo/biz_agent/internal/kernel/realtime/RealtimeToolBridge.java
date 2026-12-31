package com.yovo.biz_agent.internal.kernel.realtime;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.yovo.biz_agent.internal.port.ToolPort;
import com.yovo.biz_agent.model.session.ActiveToolExecution;
import com.yovo.biz_agent.model.tool.PendingApproval;
import com.yovo.biz_agent.model.tool.ToolCategory;
import com.yovo.biz_agent.model.tool.ToolExecutionClass;
import com.yovo.biz_agent.model.tool.ToolInvocationState;
import com.yovo.biz_agent.model.tool.ToolOrigin;
import com.yovo.biz_agent.model.tool.ToolSpec;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 实时通道在途工具与 HITL 人工审批状态桥接器：
 * <ul>
 *   <li>以 {@code Map<callId, ActiveToolExecution>} 精确追踪并发多工具执行，彻底消除多工具覆盖 {@code activeToolName}；</li>
 *   <li>完整透传 {@link ToolCategory} / {@link ToolExecutionClass} / {@link ToolOrigin} / {@link ToolInvocationState}；</li>
 *   <li>实时查询当前会话未决 {@link PendingApproval}，让语音通话与悬浮球真实感知 HITL 挂起并挂起生成看门狗。</li>
 * </ul>
 */
final class RealtimeToolBridge {

    record ToolTraceMeta(
            @NonNull String displayName,
            @NonNull ToolCategory category,
            @NonNull ToolOrigin origin,
            @NonNull String argumentsJson,
            long startedAtMs) {
    }

    private final Map<String, ActiveToolExecution> inFlightTools = new LinkedHashMap<>();
    private final Map<String, PendingApproval> delegatedApprovals = new LinkedHashMap<>();
    private final Map<String, ToolTraceMeta> activeTraceMeta = new LinkedHashMap<>();

    boolean hasInFlightTools() {
        return !inFlightTools.isEmpty();
    }

    int inFlightCount() {
        return inFlightTools.size();
    }

    @NonNull
    List<String> inFlightCallIds() {
        return inFlightTools.isEmpty() ? List.of() : List.copyOf(inFlightTools.keySet());
    }

    @NonNull
    ActiveToolExecution onToolStarted(
            @NonNull String callId,
            @NonNull String toolName,
            @Nullable ToolSpec spec,
            long nowMs) {
        ActiveToolExecution exec = new ActiveToolExecution(
                callId,
                toolName,
                spec != null ? spec.category() : ToolCategory.EXTERNAL_SERVICE,
                spec != null ? spec.executionClass() : ToolExecutionClass.INTERACTIVE_TURN,
                spec != null ? spec.origin() : ToolOrigin.HOST_ENDPOINT,
                ToolInvocationState.EXECUTING,
                spec == null || spec.annotations().readOnly(),
                spec != null && spec.asyncBackground(),
                null,
                0,
                nowMs);
        inFlightTools.put(callId, exec);
        return exec;
    }

    void onToolFinished(@NonNull String callId) {
        inFlightTools.remove(callId);
    }

    void putTraceMeta(@NonNull String callId, @NonNull ToolTraceMeta meta) {
        activeTraceMeta.put(callId, meta);
    }

    @Nullable
    ToolTraceMeta removeTraceMeta(@NonNull String callId) {
        return activeTraceMeta.remove(callId);
    }

    int activeTraceMetaCount() {
        return activeTraceMeta.size();
    }

    void clearActiveMeta() {
        activeTraceMeta.clear();
    }

    void trackDelegatedApproval(@NonNull String delegationId, @NonNull PendingApproval approval) {
        delegatedApprovals.put(delegationId, approval);
    }

    void clearDelegatedApproval(@NonNull String delegationId) {
        delegatedApprovals.remove(delegationId);
    }

    void clearAllDelegatedApprovals() {
        delegatedApprovals.clear();
    }

    /** 当某张 HITL 审批票据被用户批准/拒绝或超时终结时，立即从委派跟踪表中移除。 */
    boolean onApprovalResolved(@NonNull String ticketId) {
        return delegatedApprovals.values().removeIf(a -> ticketId.equals(a.approvalId()));
    }

    @Nullable
    String primaryToolName() {
        if (inFlightTools.isEmpty()) {
            return null;
        }
        return inFlightTools.values().iterator().next().toolName();
    }

    /**
     * 合并当前会话未决 HITL 审批态并输出不可变在途工具列表。
     */
    @NonNull
    List<ActiveToolExecution> snapshotTools(@Nullable PendingApproval sessionApproval) {
        if (inFlightTools.isEmpty()) {
            return List.of();
        }
        if (sessionApproval == null) {
            return List.copyOf(inFlightTools.values());
        }
        List<ActiveToolExecution> out = new ArrayList<>(inFlightTools.size());
        for (ActiveToolExecution item : inFlightTools.values()) {
            if (sessionApproval.callId().equals(item.callId())) {
                out.add(item.withState(ToolInvocationState.AWAITING_HUMAN, null));
            } else {
                out.add(item);
            }
        }
        return List.copyOf(out);
    }

    @Nullable
    PendingApproval resolveSessionPendingApproval(@Nullable ToolPort toolPort, @Nullable String sessionId) {
        if (toolPort != null && sessionId != null && !sessionId.isBlank()) {
            List<PendingApproval> approvals = toolPort.listPendingApprovals(sessionId);
            if (!approvals.isEmpty()) {
                return approvals.get(0);
            }
        }
        if (!delegatedApprovals.isEmpty()) {
            for (PendingApproval tracked : delegatedApprovals.values()) {
                if (toolPort != null && tracked.sessionId() != null && !tracked.sessionId().isBlank()) {
                    List<PendingApproval> live = toolPort.listPendingApprovals(tracked.sessionId());
                    if (!live.isEmpty()) {
                        return live.get(0);
                    }
                }
                return tracked;
            }
        }
        return null;
    }

    void clear() {
        inFlightTools.clear();
        delegatedApprovals.clear();
        activeTraceMeta.clear();
    }
}
