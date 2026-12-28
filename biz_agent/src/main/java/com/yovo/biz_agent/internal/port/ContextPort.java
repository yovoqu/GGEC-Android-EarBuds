package com.yovo.biz_agent.internal.port;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.yovo.biz_agent.model.agent.HostPersonaOverride;
import com.yovo.biz_agent.model.context.AssembledPrompt;
import com.yovo.biz_agent.model.context.CompactionCheckpoint;
import com.yovo.biz_agent.model.model.ResolvedModelEndpoint;
import com.yovo.biz_agent.model.session.AgentMessage;
import com.yovo.biz_agent.model.session.AgentUsage;
import com.yovo.biz_agent.model.tool.ToolSpec;
import com.yovo.biz_agent.spi.AgentSpec;

import java.util.List;
import java.util.Objects;

/** Context Engine 统一对外端口（供 Agent Core 调用，杜绝跨引擎内部类耦合）。 */
public interface ContextPort {

    record AssemblyRequest(
            @NonNull AgentSpec agentSpec,
            @NonNull HostPersonaOverride hostPersona,
            @NonNull String sessionId,
            @NonNull List<AgentMessage> fullHistory,
            @NonNull List<ToolSpec> visibleTools,
            @Nullable ResolvedModelEndpoint activeEndpoint,
            @Nullable String latestUserText,
            @Nullable String beliefSummary,
            @Nullable String dynamicContextNote,
            int modelContextWindowTokens,
            int reservedOutputTokens) {
        public AssemblyRequest {
            Objects.requireNonNull(agentSpec, "agentSpec");
            Objects.requireNonNull(hostPersona, "hostPersona");
            Objects.requireNonNull(sessionId, "sessionId");
            fullHistory = List.copyOf(Objects.requireNonNull(fullHistory, "fullHistory"));
            visibleTools = List.copyOf(Objects.requireNonNull(visibleTools, "visibleTools"));
        }
    }

    record SubAgentForkRequest(
            @NonNull AgentSpec subAgentSpec,
            @NonNull HostPersonaOverride hostPersona,
            @NonNull String childSessionId,
            @NonNull String taskBrief,
            @Nullable String sharedContextExcerpt,
            @NonNull List<ToolSpec> visibleTools,
            int modelContextWindowTokens) {
        public SubAgentForkRequest {
            Objects.requireNonNull(subAgentSpec, "subAgentSpec");
            Objects.requireNonNull(hostPersona, "hostPersona");
            Objects.requireNonNull(childSessionId, "childSessionId");
            Objects.requireNonNull(taskBrief, "taskBrief");
            visibleTools = List.copyOf(Objects.requireNonNull(visibleTools, "visibleTools"));
        }
    }

    @NonNull
    AssembledPrompt assemble(@NonNull AssemblyRequest request);

    @NonNull
    AssembledPrompt forkForSubAgent(@NonNull SubAgentForkRequest request);

    /** 用真实模型返回的 Usage 校准内部 Token 估算系数。 */
    void recordActualUsage(int estimatedInputTokens, @NonNull AgentUsage actualUsage);

    @Nullable
    CompactionCheckpoint getCheckpoint(@NonNull String sessionId);

    void clearSession(@NonNull String sessionId);
}
