package com.yovo.biz_agent.model.session;

/** 模型单轮 Token 用量。 */
public record AgentUsage(
        int inputTokens,
        int outputTokens,
        int totalTokens,
        int reasoningTokens) {

    public static final AgentUsage EMPTY = new AgentUsage(0, 0, 0, 0);

    public AgentUsage {
        inputTokens = Math.max(0, inputTokens);
        outputTokens = Math.max(0, outputTokens);
        totalTokens = Math.max(totalTokens, inputTokens + outputTokens);
        reasoningTokens = Math.max(0, reasoningTokens);
    }

    public boolean isEmpty() {
        return totalTokens == 0;
    }
}
