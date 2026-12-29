package com.yovo.biz_agent.model.tool;

import androidx.annotation.NonNull;

import java.util.List;
import java.util.Objects;

/**
 * 单轮工具批次调度的聚合结果：全部完成，或因命中 HITL 高危策略而挂起等待人工审批。
 */
public sealed interface ToolBatchDispatchResult {

    /** 批次内所有工具调用均已按因果顺序执行完毕。 */
    record Completed(@NonNull List<ToolCallOutput> outputs) implements ToolBatchDispatchResult {
        public Completed {
            outputs = List.copyOf(Objects.requireNonNull(outputs, "outputs"));
        }
    }

    /** 批次在当前屏障段命中 HITL 审批，已产出挂起票据，并保留已完成输出与尚未派发的剩余调用。 */
    record SuspendedForApproval(
            @NonNull List<PendingApproval> tickets,
            @NonNull List<ToolCallOutput> alreadyDone,
            @NonNull List<ToolCallRequest> remainingCalls) implements ToolBatchDispatchResult {
        public SuspendedForApproval {
            tickets = List.copyOf(Objects.requireNonNull(tickets, "tickets"));
            alreadyDone = List.copyOf(Objects.requireNonNull(alreadyDone, "alreadyDone"));
            remainingCalls = List.copyOf(Objects.requireNonNull(remainingCalls, "remainingCalls"));
        }

        public SuspendedForApproval(
                @NonNull List<PendingApproval> tickets,
                @NonNull List<ToolCallOutput> alreadyDone) {
            this(tickets, alreadyDone, List.of());
        }
    }
}
