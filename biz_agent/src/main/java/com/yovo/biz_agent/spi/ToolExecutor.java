package com.yovo.biz_agent.spi;

import androidx.annotation.NonNull;

import com.yovo.biz_agent.model.tool.ToolInvocationContext;
import com.yovo.biz_agent.model.tool.ToolOutcome;
import com.yovo.biz_agent.model.tool.ToolSpec;

import java.util.function.Consumer;

/** MCP 风格统一工具执行器契约。 */
public interface ToolExecutor {

    @NonNull
    ToolSpec spec();

    void execute(@NonNull ToolInvocationContext context,
                 @NonNull String argumentsJson,
                 @NonNull Consumer<ToolOutcome> callback);
}
