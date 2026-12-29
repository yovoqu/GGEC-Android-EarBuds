package com.yovo.biz_agent.internal.port;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.yovo.biz_agent.api.AgentSubscription;
import com.yovo.biz_agent.model.media.PerceivedMediaFrame;
import com.yovo.biz_agent.model.session.AgentMessage;
import com.yovo.biz_agent.model.tool.PendingApproval;
import com.yovo.biz_agent.model.tool.ToolSpec;

import java.util.List;
import java.util.Objects;

/**
 * 实时全双工通道 ↔ Agent Harness 异步委派端口（纯协议无关契约）：
 * <ul>
 *   <li>隔离实时内核（{@code internal/kernel/realtime}）与执行编排核心（{@code RunCoordinator / ReasoningLoop}）；</li>
 *   <li>当任意支持 {@code CLIENT_DELEGATION} 的语音通道触发委派时，将最近实时转写、视觉感知帧与完整可委派工具集
 *       交由 Agent Harness 全量执行（覆盖 Policy / HITL / Tool / Memory / Skill / MCP / 多模态 Reasoner）；</li>
 *   <li>通过结构化 {@link ProgressSink} 将静默进度（thinking）、人工审批引导与最终口语结论（commentary）回流至快脑通道。</li>
 * </ul>
 */
public interface RealtimeDelegationPort {

    record DelegationRequest(
            @NonNull String delegationId,
            @NonNull String realtimeSessionId,
            @NonNull String agentId,
            @NonNull String delegationType,
            @Nullable String target,
            @Nullable String payloadJson,
            @NonNull List<AgentMessage> recentTranscripts,
            @Nullable String liveUserText,
            @Nullable PerceivedMediaFrame latestVisualFrame,
            @NonNull List<ToolSpec> delegatableTools) {
        public DelegationRequest {
            Objects.requireNonNull(delegationId, "delegationId");
            Objects.requireNonNull(realtimeSessionId, "realtimeSessionId");
            Objects.requireNonNull(agentId, "agentId");
            Objects.requireNonNull(delegationType, "delegationType");
            recentTranscripts = List.copyOf(Objects.requireNonNull(recentTranscripts, "recentTranscripts"));
            delegatableTools = List.copyOf(Objects.requireNonNull(delegatableTools, "delegatableTools"));
        }
    }

    interface ProgressSink {
        /** 后台静默进度（调用工具、检索记忆等），对应全双工通道的 silent thinking 注入。 */
        void onSilentProgress(@NonNull String delegationId, @NonNull String statusText);

        /** 需要用户确认的高风险 HITL 工具审批提示，可由快脑口语引导用户在屏幕确认。 */
        void onApprovalPrompt(@NonNull String delegationId, @NonNull PendingApproval approval);

        /** 委派任务执行完成，返回适合快脑口语转述的精炼结论。 */
        void onCompleted(@NonNull String delegationId, @NonNull String speakableResult);

        /** 委派任务失败（非外部取消），返回适合快脑温和告知用户的简短说明。 */
        void onFailed(@NonNull String delegationId, @NonNull String errorSummary);
    }

    /** 提交一次实时客户端委派任务，返回可随时取消的句柄（如实时会话关闭或重连时级联取消）。 */
    @NonNull
    AgentSubscription execute(@NonNull DelegationRequest request, @NonNull ProgressSink sink);
}
