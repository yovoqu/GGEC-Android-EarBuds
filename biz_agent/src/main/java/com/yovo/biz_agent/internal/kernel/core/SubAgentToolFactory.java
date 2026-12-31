package com.yovo.biz_agent.internal.kernel.core;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.yovo.biz_agent.internal.port.SubAgentPort;
import com.yovo.biz_agent.model.run.RunBudget;
import com.yovo.biz_agent.model.tool.ToolAnnotations;
import com.yovo.biz_agent.model.tool.ToolCategory;
import com.yovo.biz_agent.model.tool.ToolError;
import com.yovo.biz_agent.model.tool.ToolExecutionClass;
import com.yovo.biz_agent.model.tool.ToolInvocationContext;
import com.yovo.biz_agent.model.tool.ToolOrigin;
import com.yovo.biz_agent.model.tool.ToolOutcome;
import com.yovo.biz_agent.model.tool.ToolRiskTier;
import com.yovo.biz_agent.model.tool.ToolSpec;
import com.yovo.biz_agent.spi.SubAgentSpec;
import com.yovo.biz_agent.spi.ToolExecutor;

import org.json.JSONException;
import org.json.JSONObject;

import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.function.Consumer;
import java.util.function.Function;

/**
 * Agent-as-Tool 标准封装工厂：将任意 {@link SubAgentSpec} 封装为可被主 Agent 调用的标准 {@link ToolExecutor}，
 * 自动绑定当前会话/父 Run 的 {@link CancellationScope}，实现父取消向子代理的无缝级联。
 */
public final class SubAgentToolFactory {

    private static final String PARAMETERS_SCHEMA = """
            {
              "type": "object",
              "properties": {
                "task_brief": {
                  "type": "string",
                  "minLength": 1,
                  "description": "Concise task instructions for the sub-agent."
                },
                "context_excerpt": {
                  "type": "string",
                  "description": "Optional short excerpt of relevant context to pass to the sub-agent."
                }
              },
              "required": ["task_brief"],
              "additionalProperties": false
            }
            """;

    private static final String OUTPUT_SCHEMA = """
            {
              "type": "object",
              "properties": {
                "ok": { "type": "boolean" },
                "child_run_id": { "type": "string" },
                "sub_agent_id": { "type": "string" },
                "target_agent_id": { "type": "string" },
                "summary": { "type": "string" },
                "total_tokens": { "type": "integer" },
                "duration_ms": { "type": "integer" }
              },
              "required": ["ok", "child_run_id", "sub_agent_id", "target_agent_id", "summary"]
            }
            """;

    private SubAgentToolFactory() {
    }

    @NonNull
    public static ToolExecutor createTool(
            @NonNull SubAgentSpec spec,
            @NonNull SubAgentPort subAgentPort,
            @Nullable Function<ToolInvocationContext, SubAgentPort.CancellationNode> scopeResolver) {
        Objects.requireNonNull(spec, "spec");
        Objects.requireNonNull(subAgentPort, "subAgentPort");

        String toolName = "subagent_" + sanitizeName(spec.subAgentId());
        long timeoutMs = spec.budgetOverride() != null
                ? spec.budgetOverride().maxWallTimeMs()
                : RunBudget.DEFAULT_MAX_WALL_TIME_MS;

        ToolSpec toolSpec = new ToolSpec(
                toolName,
                spec.description(),
                PARAMETERS_SCHEMA,
                ToolCategory.AGENT_ORCHESTRATION,
                ToolExecutionClass.INTERACTIVE_TURN,
                ToolAnnotations.READ_ONLY_LOCAL,
                ToolOrigin.BUILTIN_CORE,
                ToolRiskTier.TIER_0_READ_ONLY,
                timeoutMs,
                Set.of(),
                "委派子代理: " + spec.subAgentId(),
                OUTPUT_SCHEMA,
                false);

        return new ToolExecutor() {
            @NonNull
            @Override
            public ToolSpec spec() {
                return toolSpec;
            }

            @Override
            public void execute(
                    @NonNull ToolInvocationContext context,
                    @NonNull String argumentsJson,
                    @NonNull Consumer<ToolOutcome> callback) {
                String taskBrief;
                String excerpt = null;
                try {
                    JSONObject obj = new JSONObject(argumentsJson);
                    taskBrief = obj.optString("task_brief", "").trim();
                    if (obj.has("context_excerpt") && !obj.isNull("context_excerpt")) {
                        excerpt = obj.optString("context_excerpt", null);
                    }
                } catch (JSONException ex) {
                    callback.accept(new ToolOutcome.Failure(ToolError.validation(
                            "INVALID_ARGUMENTS", "Invalid JSON arguments")));
                    return;
                }
                if (taskBrief.isEmpty()) {
                    callback.accept(new ToolOutcome.Failure(ToolError.validation(
                            "INVALID_ARGUMENTS", "task_brief must not be blank")));
                    return;
                }

                ActiveRunContextRegistry.Entry parentCtx = ActiveRunContextRegistry.lookup(context.traceId());
                int effectiveDepth = Math.max(
                        context.callDepth(),
                        parentCtx != null ? parentCtx.depth() : 0);
                SubAgentPort.CancellationNode parentScope = scopeResolver != null
                        ? scopeResolver.apply(context)
                        : (parentCtx != null ? parentCtx.scope() : null);

                CompletableFuture<SubAgentPort.SubAgentResult> delegationFuture;
                if (subAgentPort instanceof SubAgentRunner runner) {
                    delegationFuture = runner.delegate(
                            context.traceId(),
                            parentScope,
                            parentCtx != null ? parentCtx.budgetGovernor() : null,
                            spec,
                            taskBrief,
                            excerpt,
                            effectiveDepth,
                            parentCtx != null ? parentCtx.sink() : null);
                } else {
                    delegationFuture = subAgentPort.delegate(
                            context.traceId(),
                            parentScope,
                            spec,
                            taskBrief,
                            excerpt,
                            effectiveDepth);
                }

                delegationFuture.whenComplete((result, err) -> {
                            if (err != null) {
                                String msg = err.getMessage() != null ? err.getMessage() : err.getClass().getSimpleName();
                                callback.accept(new ToolOutcome.Failure("SUBAGENT_EXECUTION_ERROR", msg));
                                return;
                            }
                            if (result == null) {
                                callback.accept(new ToolOutcome.Failure("SUBAGENT_EMPTY_RESULT", "Sub-agent returned null"));
                                return;
                            }
                            if (result.isSuccess()) {
                                callback.accept(ToolOutcome.Respond.json(encodeSuccessJson(result)));
                            } else {
                                String code = result.error() != null ? result.error().code() : result.finalState().name();
                                String msg = result.error() != null && result.error().detail() != null
                                        ? result.error().detail()
                                        : ("Sub-agent ended with state: " + result.finalState());
                                callback.accept(new ToolOutcome.Failure(code, msg));
                            }
                        });
            }
        };
    }

    @NonNull
    private static String encodeSuccessJson(@NonNull SubAgentPort.SubAgentResult result) {
        try {
            return new JSONObject()
                    .put("ok", true)
                    .put("child_run_id", result.childRunId())
                    .put("sub_agent_id", result.subAgentId())
                    .put("target_agent_id", result.targetAgentId())
                    .put("summary", result.summaryText())
                    .put("total_tokens", result.usage().totalTokens())
                    .put("duration_ms", result.durationMs())
                    .toString();
        } catch (JSONException ignored) {
            return "{\"ok\":true}";
        }
    }

    @NonNull
    private static String sanitizeName(@NonNull String raw) {
        String lower = raw.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9_]+", "_");
        String trimmed = lower.replaceAll("^_+|_+$", "");
        return trimmed.isEmpty() ? "worker" : trimmed;
    }
}
