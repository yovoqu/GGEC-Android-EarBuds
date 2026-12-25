package com.yovo.biz_agent.model.tool;

import com.yovo.biz_agent.model.session.ContentPart;

import androidx.annotation.NonNull;

import java.util.List;
import java.util.Map;
import java.util.Objects;

/** 统一工具执行结果（支持普通回复、静默消费、同会话交接与结构化失败）。 */
public sealed interface ToolOutcome {

    record Respond(@NonNull String resultJson, @NonNull List<ContentPart> attachments) implements ToolOutcome {
        public Respond {
            Objects.requireNonNull(resultJson, "resultJson");
            attachments = List.copyOf(Objects.requireNonNull(attachments, "attachments"));
        }

        @NonNull
        public static Respond json(@NonNull String resultJson) {
            return new Respond(resultJson, List.of());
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

    record Failure(@NonNull String errorCode, @NonNull String message) implements ToolOutcome {
        public Failure {
            Objects.requireNonNull(errorCode, "errorCode");
            Objects.requireNonNull(message, "message");
        }
    }
}
