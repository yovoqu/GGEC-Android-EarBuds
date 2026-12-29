package com.yovo.biz_agent.model.run;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.yovo.biz_agent.model.model.ModelRef;
import com.yovo.biz_agent.model.session.AgentMessage;
import com.yovo.biz_agent.model.session.AgentUsage;
import com.yovo.biz_agent.model.session.ContentPart;

import java.util.List;
import java.util.Objects;
import java.util.UUID;

/**
 * 统一 Agent 任务提交请求载荷。
 */
public record RunRequest(
        @NonNull String sessionId,
        @NonNull String agentId,
        @NonNull AgentMessage userMessage,
        @NonNull RunBudget budget,
        @NonNull ReasoningConfig reasoningConfig,
        @Nullable ResponseSchema responseSchema,
        @Nullable String dynamicContextNote,
        @Nullable ModelRef modelOverride) {

    public RunRequest(
            @NonNull String sessionId,
            @NonNull String agentId,
            @NonNull AgentMessage userMessage,
            @NonNull RunBudget budget,
            @NonNull ReasoningConfig reasoningConfig,
            @Nullable ResponseSchema responseSchema,
            @Nullable String dynamicContextNote) {
        this(sessionId, agentId, userMessage, budget, reasoningConfig, responseSchema, dynamicContextNote, null);
    }

    public RunRequest {
        Objects.requireNonNull(sessionId, "sessionId");
        Objects.requireNonNull(agentId, "agentId");
        Objects.requireNonNull(userMessage, "userMessage");
        if (sessionId.isBlank()) {
            throw new IllegalArgumentException("sessionId must not be blank");
        }
        if (agentId.isBlank()) {
            throw new IllegalArgumentException("agentId must not be blank");
        }
        budget = budget == null ? RunBudget.DEFAULT : budget;
        reasoningConfig = reasoningConfig == null ? ReasoningConfig.DISABLED : reasoningConfig;
    }

    @NonNull
    public RunRequest withModelOverride(@Nullable ModelRef override) {
        return new RunRequest(
                sessionId,
                agentId,
                userMessage,
                budget,
                reasoningConfig,
                responseSchema,
                dynamicContextNote,
                override);
    }

    @NonNull
    public static RunRequest ofText(
            @NonNull String sessionId,
            @NonNull String agentId,
            @NonNull String userText,
            long nowMs) {
        return ofText(sessionId, agentId, userText, RunBudget.DEFAULT, nowMs);
    }

    @NonNull
    public static RunRequest ofText(
            @NonNull String sessionId,
            @NonNull String agentId,
            @NonNull String userText,
            @NonNull RunBudget budget,
            long nowMs) {
        Objects.requireNonNull(userText, "userText");
        AgentMessage msg = new AgentMessage(
                "msg_" + UUID.randomUUID().toString().replace("-", ""),
                AgentMessage.Role.USER,
                List.of(new ContentPart.Text(userText)),
                AgentMessage.Status.COMPLETE,
                null,
                null,
                AgentUsage.EMPTY,
                null,
                null,
                nowMs,
                nowMs);
        return new RunRequest(sessionId, agentId, msg, budget, ReasoningConfig.DISABLED, null, null);
    }
}
