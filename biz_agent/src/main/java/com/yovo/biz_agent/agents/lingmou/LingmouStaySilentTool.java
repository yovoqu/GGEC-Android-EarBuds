package com.yovo.biz_agent.agents.lingmou;

import androidx.annotation.NonNull;

import com.yovo.biz_agent.model.tool.ToolInvocationContext;
import com.yovo.biz_agent.model.tool.ToolOutcome;
import com.yovo.biz_agent.model.tool.ToolRiskTier;
import com.yovo.biz_agent.model.tool.ToolSpec;
import com.yovo.biz_agent.spi.ToolExecutor;

import java.util.Set;
import java.util.function.Consumer;

/** 灵眸内置静默决策工具：环境声不需要打扰用户时显式调用以抑制音频输出。 */
final class LingmouStaySilentTool implements ToolExecutor {

    static final String NAME = "stay_silent";

    private static final ToolSpec SPEC = new ToolSpec(
            NAME,
            "Choose to stay silent when ambient speech or sounds do not address the assistant or need a reply.",
            "{\"type\":\"object\",\"properties\":{\"reason\":{\"type\":\"string\"}},\"required\":[\"reason\"]}",
            Set.of("lingmou_private"),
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
