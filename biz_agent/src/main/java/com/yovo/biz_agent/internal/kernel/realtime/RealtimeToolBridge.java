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

    private final Map<String, ActiveToolExecution> inFlightTools = new LinkedHashMap<>();

    boolean hasInFlightTools() {
        return !inFlightTools.isEmpty();
    }

    int inFlightCount() {
        return inFlightTools.size();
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
                spec != null ? spec.origin() : ToolOrigin.BUILTIN_CORE,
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
        if (toolPort == null || sessionId == null || sessionId.isBlank()) {
            return null;
        }
        List<PendingApproval> approvals = toolPort.listPendingApprovals(sessionId);
        return approvals.isEmpty() ? null : approvals.get(0);
    }

    void clear() {
        inFlightTools.clear();
    }
}
