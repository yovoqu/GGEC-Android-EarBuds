package com.yovo.biz_agent.model.session;

/** 模型单轮 Token 用量（含推理与服务端 Prompt Cache 读写统计）。 */
public record AgentUsage(
        int inputTokens,
        int outputTokens,
        int totalTokens,
        int reasoningTokens,
        int cacheReadInputTokens,
        int cacheCreationInputTokens) {

    public static final AgentUsage EMPTY = new AgentUsage(0, 0, 0, 0, 0, 0);

    public AgentUsage(
            int inputTokens,
            int outputTokens,
            int totalTokens,
            int reasoningTokens) {
        this(inputTokens, outputTokens, totalTokens, reasoningTokens, 0, 0);
    }

    public AgentUsage {
        inputTokens = Math.max(0, inputTokens);
        outputTokens = Math.max(0, outputTokens);
        totalTokens = Math.max(totalTokens, inputTokens + outputTokens);
        reasoningTokens = Math.max(0, reasoningTokens);
        cacheReadInputTokens = Math.max(0, cacheReadInputTokens);
        cacheCreationInputTokens = Math.max(0, cacheCreationInputTokens);
    }

    public boolean isEmpty() {
        return totalTokens == 0;
    }

    public AgentUsage plus(AgentUsage other) {
        if (other == null || other.isEmpty()) {
            return this;
        }
        return new AgentUsage(
                inputTokens + other.inputTokens,
                outputTokens + other.outputTokens,
                totalTokens + other.totalTokens,
                reasoningTokens + other.reasoningTokens,
                cacheReadInputTokens + other.cacheReadInputTokens,
                cacheCreationInputTokens + other.cacheCreationInputTokens);
    }
}
