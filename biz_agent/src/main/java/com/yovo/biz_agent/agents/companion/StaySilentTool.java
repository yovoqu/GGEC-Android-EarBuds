package com.yovo.biz_agent.agents.companion;

import androidx.annotation.NonNull;

import com.yovo.biz_agent.spi.ToolExecutor;
import com.yovo.biz_agent.model.tool.ToolInvocationContext;
import com.yovo.biz_agent.model.tool.ToolOutcome;
import com.yovo.biz_agent.model.tool.ToolRiskTier;
import com.yovo.biz_agent.model.tool.ToolSpec;

import java.util.Set;
import java.util.function.Consumer;

/**
 * 主动式陪伴 Agent 独占私有工具（仅属于 agents/companion，绝不放入公共核心）：
 * 模型判断当前无需开口打扰用户时调用此工具，返回 {@link ToolOutcome.Silence} 保持零音频静默。
 */
final class StaySilentTool implements ToolExecutor {

    public static final String TOOL_NAME = "stay_silent";

    private static final ToolSpec SPEC = new ToolSpec(
            TOOL_NAME,
            "Call this tool instead of speaking whenever the user is NOT addressing you and no proactive help is needed (background noise, other people talking, casual self-talk, incomplete thoughts).",
            "{\"type\":\"object\",\"properties\":{\"reason\":{\"type\":\"string\",\"description\":\"Brief reason why staying silent is best right now.\"}},\"required\":[\"reason\"]}",
            Set.of("companion_private"),
            ToolRiskTier.TIER_0_READ_ONLY,
            2_000L);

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
        callback.accept(new ToolOutcome.Silence("{\"ok\":true,\"silent\":true}"));
    }
}
