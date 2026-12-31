package com.yovo.biz_agent.agents.yobot;

import androidx.annotation.NonNull;

import com.yovo.biz_agent.model.model.ModelCapability;
import com.yovo.biz_agent.model.tool.ToolAnnotations;
import com.yovo.biz_agent.model.tool.ToolCategory;
import com.yovo.biz_agent.model.tool.ToolExecutionClass;
import com.yovo.biz_agent.model.tool.ToolInvocationContext;
import com.yovo.biz_agent.model.tool.ToolOrigin;
import com.yovo.biz_agent.model.tool.ToolOutcome;
import com.yovo.biz_agent.model.tool.ToolRiskTier;
import com.yovo.biz_agent.model.tool.ToolSpec;
import com.yovo.biz_agent.spi.ToolExecutor;

import java.util.Set;
import java.util.function.Consumer;

/** YoBot 私有反射工具：在主动陪伴模式下环境声不需要打扰用户时显式调用以静默收口。 */
final class YoBotStaySilentTool implements ToolExecutor {

    static final String NAME = "stay_silent";

    private static final String OUTPUT_SCHEMA = "{"
            + "\"type\":\"object\","
            + "\"properties\":{\"silent\":{\"type\":\"boolean\"}},"
            + "\"required\":[\"silent\"]"
            + "}";

    private static final ToolSpec SPEC = new ToolSpec(
            NAME,
            "Call this tool when ambient audio does not address you or require a spoken reply, so you remain quietly observant.",
            "{\"type\":\"object\",\"properties\":{\"reason\":{\"type\":\"string\",\"description\":\"Brief reason why no spoken reply is needed\"}},\"additionalProperties\":false}",
            ToolCategory.AGENT_ORCHESTRATION,
            ToolExecutionClass.REFLEX_INLINE,
            ToolAnnotations.READ_ONLY_LOCAL,
            ToolOrigin.AGENT_PRIVATE,
            ToolRiskTier.TIER_0_READ_ONLY,
            2_000L,
            Set.of(ModelCapability.TOOL_CALLING),
            "保持静默观察",
            OUTPUT_SCHEMA,
            true);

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
        callback.accept(new ToolOutcome.Silence("{\"silent\":true}"));
    }
}
