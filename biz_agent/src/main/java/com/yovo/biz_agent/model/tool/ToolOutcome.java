package com.yovo.biz_agent.model.tool;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.yovo.biz_agent.model.session.ContentPart;

import java.util.List;
import java.util.Map;
import java.util.Objects;

/** 统一工具执行结果（支持普通回复、静默消费、同会话交接、大小脑异步升级与结构化失败）。 */
public sealed interface ToolOutcome {

    record Respond(
            @NonNull String resultJson,
            @NonNull List<ContentPart> attachments,
            @Nullable String modelGuidance,
            @Nullable String displaySummary) implements ToolOutcome {

        public Respond(@NonNull String resultJson, @NonNull List<ContentPart> attachments) {
            this(resultJson, attachments, null, null);
        }

        public Respond {
            Objects.requireNonNull(resultJson, "resultJson");
            attachments = List.copyOf(Objects.requireNonNull(attachments, "attachments"));
            modelGuidance = (modelGuidance != null && !modelGuidance.isBlank()) ? modelGuidance.trim() : null;
            displaySummary = (displaySummary != null && !displaySummary.isBlank()) ? displaySummary.trim() : null;
        }

        @NonNull
        public static Respond json(@NonNull String resultJson) {
            return new Respond(resultJson, List.of(), null, null);
        }

        @NonNull
        public static Respond json(@NonNull String resultJson, @Nullable String modelGuidance) {
            return new Respond(resultJson, List.of(), modelGuidance, null);
        }
    }

    /** 静默消费（回写 tool output 但不触发模型开口）。 */
    record Silence(@NonNull String resultJson) implements ToolOutcome {
        public Silence {
            Objects.requireNonNull(resultJson, "resultJson");
        }
    }

    /** 触发运行时交接（通过能力标签或显式目标 ID 由运行时仲裁）。 */
    record Handoff(
            @NonNull String targetCapabilityOrAgentId,
            @NonNull String summary,
            @NonNull Map<String, String> stateDelta) implements ToolOutcome {
        public Handoff {
            Objects.requireNonNull(targetCapabilityOrAgentId, "targetCapabilityOrAgentId");
            Objects.requireNonNull(summary, "summary");
            stateDelta = Map.copyOf(Objects.requireNonNull(stateDelta, "stateDelta"));
        }
    }

    /** 将复杂多步思考/总结/规划任务从 System 1 异步升级至 System 2（DualBrainCoordinator）。 */
    record EscalateToReasoner(
            @NonNull String goal,
            @Nullable String extraContext,
            int urgency) implements ToolOutcome {
        public EscalateToReasoner {
            Objects.requireNonNull(goal, "goal");
            urgency = Math.max(1, Math.min(10, urgency));
        }
    }

    record Failure(@NonNull ToolError error) implements ToolOutcome {
        public Failure {
            Objects.requireNonNull(error, "error");
        }

        public Failure(@NonNull String errorCode, @NonNull String message) {
            this(ToolError.fromLegacy(errorCode, message));
        }

        @NonNull
        public String errorCode() {
            return error.code();
        }

        @NonNull
        public String message() {
            return error.message();
        }

        public boolean retryable() {
            return error.retryable();
        }

        public boolean tripsCircuitBreaker() {
            return error.tripsCircuitBreaker();
        }

        @Nullable
        public String recoveryGuidance() {
            return error.recoveryGuidance();
        }
    }
}
