package com.yovo.biz_agent.agents.yobot;

import androidx.annotation.NonNull;

import com.yovo.biz_agent.model.model.ModelCapability;
import com.yovo.biz_agent.model.tool.ToolAnnotations;
import com.yovo.biz_agent.model.tool.ToolCategory;
import com.yovo.biz_agent.model.tool.ToolError;
import com.yovo.biz_agent.model.tool.ToolExecutionClass;
import com.yovo.biz_agent.model.tool.ToolInvocationContext;
import com.yovo.biz_agent.model.tool.ToolOrigin;
import com.yovo.biz_agent.model.tool.ToolOutcome;
import com.yovo.biz_agent.model.tool.ToolRiskTier;
import com.yovo.biz_agent.model.tool.ToolSpec;
import com.yovo.biz_agent.spi.ToolExecutor;

import org.json.JSONException;
import org.json.JSONObject;

import java.util.Set;
import java.util.function.Consumer;

/**
 * YoBot 私有大小脑委派工具：
 * 将复杂多步思考、方案对比、长记忆综合分析从 System 1 实时通道异步升级给 System 2 慢脑执行，
 * 避免实时语音出现死寂等待。
 */
final class YoBotEscalateReasonerTool implements ToolExecutor {

    static final String NAME = "escalate_to_reasoner";

    private static final String OUTPUT_SCHEMA = "{"
            + "\"type\":\"object\","
            + "\"properties\":{"
            + "\"accepted\":{\"type\":\"boolean\"},"
            + "\"status\":{\"type\":\"string\"},"
            + "\"task_id\":{\"type\":\"string\"},"
            + "\"note\":{\"type\":\"string\"}"
            + "},"
            + "\"required\":[\"accepted\"]"
            + "}";

    private static final ToolSpec SPEC = new ToolSpec(
            NAME,
            "Delegate a complex planning, comparison, synthesis, or deep-thinking goal to the asynchronous System 2 reasoning engine so the live voice conversation stays responsive.",
            "{\"type\":\"object\",\"properties\":{\"goal\":{\"type\":\"string\",\"minLength\":1,\"description\":\"Clear objective for deep reasoning\"},\"context\":{\"type\":\"string\",\"description\":\"Optional relevant facts from the current turn\"},\"urgency\":{\"type\":\"integer\",\"minimum\":1,\"maximum\":10,\"description\":\"1-10 urgency for proactive follow-up (default 7)\"}},\"required\":[\"goal\"],\"additionalProperties\":false}",
            ToolCategory.AGENT_ORCHESTRATION,
            ToolExecutionClass.INTERACTIVE_TURN,
            ToolAnnotations.READ_ONLY_LOCAL,
            ToolOrigin.AGENT_PRIVATE,
            ToolRiskTier.TIER_0_READ_ONLY,
            3_000L,
            Set.of(ModelCapability.TOOL_CALLING),
            "深度思考分析",
            OUTPUT_SCHEMA,
            false);

    @NonNull
    @Override
    public ToolSpec spec() {
        return SPEC;
    }

    @Override
    public void execute(
            @NonNull ToolInvocationContext context,
            @NonNull String argumentsJson,
            @NonNull Consumer<ToolOutcome> callback) {
        try {
            JSONObject obj = new JSONObject(argumentsJson);
            String goal = obj.optString("goal", "").trim();
            if (goal.isEmpty()) {
                callback.accept(new ToolOutcome.Failure(ToolError.validation(
                        "INVALID_ARGUMENTS", "goal is required")));
                return;
            }
            String extraContext = obj.optString("context", "").trim();
            int urgency = Math.max(1, Math.min(10, obj.optInt("urgency", 7)));
            callback.accept(new ToolOutcome.EscalateToReasoner(
                    goal,
                    extraContext.isEmpty() ? null : extraContext,
                    urgency));
        } catch (JSONException ex) {
            callback.accept(new ToolOutcome.Failure(ToolError.validation(
                    "INVALID_ARGUMENTS",
                    ex.getMessage() != null ? ex.getMessage() : "Invalid JSON arguments")));
        }
    }
}
