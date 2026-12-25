package com.yovo.biz_agent.internal.kernel.orchestration;

import androidx.annotation.NonNull;

import com.yovo.biz_agent.spi.ToolExecutor;
import com.yovo.biz_agent.model.tool.ToolInvocationContext;
import com.yovo.biz_agent.model.tool.ToolOutcome;
import com.yovo.biz_agent.model.tool.ToolRiskTier;
import com.yovo.biz_agent.model.tool.ToolSpec;

import org.json.JSONException;
import org.json.JSONObject;

import java.util.Objects;
import java.util.Set;
import java.util.function.Consumer;

/**
 * Agent-as-a-Tool 协作适配器（Google ADK / Supervisor 模式）：
 * 将任意专家子 Agent 包装成标准 {@link ToolExecutor}，主 Agent 始终保留会话控制权。
 */
public final class AgentToolAdapter implements ToolExecutor {

    @FunctionalInterface
    public interface SubAgentInvoker {
        void invoke(@NonNull String targetAgentId,
                    @NonNull String taskPrompt,
                    @NonNull Consumer<String> onResult,
                    @NonNull Consumer<String> onError);
    }

    private final String targetAgentId;
    private final ToolSpec spec;
    private final SubAgentInvoker invoker;

    public AgentToolAdapter(
            @NonNull String toolName,
            @NonNull String description,
            @NonNull String targetAgentId,
            @NonNull SubAgentInvoker invoker) {
        this.targetAgentId = Objects.requireNonNull(targetAgentId, "targetAgentId");
        this.invoker = Objects.requireNonNull(invoker, "invoker");
        this.spec = new ToolSpec(
                Objects.requireNonNull(toolName, "toolName"),
                Objects.requireNonNull(description, "description"),
                "{\"type\":\"object\",\"properties\":{\"task\":{\"type\":\"string\"}},\"required\":[\"task\"]}",
                Set.of("delegation", "external"),
                ToolRiskTier.TIER_0_READ_ONLY,
                30_000L);
    }

    @NonNull
    @Override
    public ToolSpec spec() {
        return spec;
    }

    @Override
    public void execute(
            @NonNull ToolInvocationContext context,
            @NonNull String argumentsJson,
            @NonNull Consumer<ToolOutcome> callback) {
        String task;
        try {
            task = new JSONObject(argumentsJson).optString("task", "").trim();
        } catch (JSONException ex) {
            callback.accept(new ToolOutcome.Failure("INVALID_ARGS", "Invalid delegation JSON"));
            return;
        }
        if (task.isEmpty()) {
            callback.accept(new ToolOutcome.Failure("INVALID_ARGS", "task is required"));
            return;
        }
        invoker.invoke(
                targetAgentId,
                task,
                result -> {
                    try {
                        callback.accept(ToolOutcome.Respond.json(
                                new JSONObject().put("agent", targetAgentId).put("result", result).toString()));
                    } catch (JSONException ignored) {
                        callback.accept(ToolOutcome.Respond.json("{\"result\":\"ok\"}"));
                    }
                },
                err -> callback.accept(new ToolOutcome.Failure("SUB_AGENT_FAILED", err)));
    }
}
