package com.yovo.biz_agent.internal.kernel.runtime;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.yovo.biz_agent.internal.kernel.core.RunCoordinator;
import com.yovo.biz_agent.internal.kernel.tool.ToolEngineImpl;
import com.yovo.biz_agent.internal.kernel.workflow.SuperstepWorkflowEngine;
import com.yovo.biz_agent.model.tool.ApprovalDecisionKind;
import com.yovo.biz_agent.model.tool.ApprovalResolution;
import com.yovo.biz_agent.model.tool.PendingApproval;
import com.yovo.biz_agent.model.workflow.WorkflowCommand;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 统一 HITL 人工审批路由器：
 * <ul>
 *   <li>横跨 {@link SuperstepWorkflowEngine}、{@link RunCoordinator}（含主 Run 与子 Sub-Agent Run）与 {@link ToolEngineImpl}；</li>
 *   <li>完整支持 {@link ApprovalDecisionKind}（{@code ALLOW_ONCE / ALLOW_SESSION / DENY_ONCE / DENY_ALWAYS}）与参数修订；</li>
 *   <li>在工作流取消时精确清理归属该 {@code runId} 的待决审批票据，防止快照幽灵票据。</li>
 * </ul>
 */
public final class RuntimeApprovalRouter {

    private final RunCoordinator runCoordinator;
    private final SuperstepWorkflowEngine workflowEngine;
    private final ToolEngineImpl toolEngine;
    private final Map<String, PendingApproval> workflowPendingApprovals = new ConcurrentHashMap<>();

    public RuntimeApprovalRouter(
            @NonNull RunCoordinator runCoordinator,
            @NonNull SuperstepWorkflowEngine workflowEngine,
            @NonNull ToolEngineImpl toolEngine) {
        this.runCoordinator = Objects.requireNonNull(runCoordinator, "runCoordinator");
        this.workflowEngine = Objects.requireNonNull(workflowEngine, "workflowEngine");
        this.toolEngine = Objects.requireNonNull(toolEngine, "toolEngine");
    }

    public void recordWorkflowApproval(@NonNull PendingApproval approval) {
        workflowPendingApprovals.put(approval.approvalId(), Objects.requireNonNull(approval, "approval"));
    }

    public void removeWorkflowApproval(@NonNull String approvalId) {
        workflowPendingApprovals.remove(Objects.requireNonNull(approvalId, "approvalId"));
    }

    /** 精确清理指定工作流 Run 下所有未决审批票据。 */
    public int clearWorkflowApprovalsForRun(@NonNull String runId) {
        Objects.requireNonNull(runId, "runId");
        int[] removed = {0};
        workflowPendingApprovals.entrySet().removeIf(entry -> {
            PendingApproval approval = entry.getValue();
            if (runId.equals(approval.runId()) || runId.equals(approval.sessionId())) {
                removed[0]++;
                return true;
            }
            return false;
        });
        return removed[0];
    }

    /** 按布尔批准快捷入口路由裁决。 */
    public boolean resolve(
            @NonNull String approvalId,
            boolean approved,
            @Nullable String modifiedArgsJson) {
        ApprovalResolution resolution = approved
                ? new ApprovalResolution(approvalId, ApprovalDecisionKind.ALLOW_ONCE, modifiedArgsJson, null)
                : ApprovalResolution.denyOnce(approvalId, "Rejected by user");
        return resolve(resolution);
    }

    /** 完整语义 HITL 裁决路由（支持 {@code ALLOW_ONCE / ALLOW_SESSION / DENY_ONCE / DENY_ALWAYS}）。 */
    public boolean resolve(@NonNull ApprovalResolution resolution) {
        Objects.requireNonNull(resolution, "resolution");
        String approvalId = resolution.ticketId();

        PendingApproval wfPending = workflowPendingApprovals.remove(approvalId);
        if (wfPending != null) {
            if (resolution.decision().isApproved()) {
                Object payload = resolution.editedArgumentsJson() != null
                        ? resolution.editedArgumentsJson()
                        : Boolean.TRUE;
                workflowEngine.resume(
                        wfPending.sessionId(),
                        new WorkflowCommand.Resume(approvalId, payload));
            } else {
                String reason = resolution.reason() != null && !resolution.reason().isBlank()
                        ? resolution.reason()
                        : "Approval rejected by user";
                workflowEngine.cancel(wfPending.sessionId(), reason);
            }
            return true;
        }

        if (runCoordinator.resolveApprovalAny(resolution)) {
            return true;
        }
        return toolEngine.resolveApproval(resolution, null);
    }

    /** 汇总当前平台全部未决 HITL 审批票据。 */
    @NonNull
    public List<PendingApproval> listAllPending() {
        List<PendingApproval> merged = new ArrayList<>();
        merged.addAll(toolEngine.listPendingApprovals());
        merged.addAll(workflowPendingApprovals.values());
        return List.copyOf(merged);
    }
}
