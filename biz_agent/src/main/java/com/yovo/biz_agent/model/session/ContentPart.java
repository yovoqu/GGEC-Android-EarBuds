package com.yovo.biz_agent.model.session;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.yovo.biz_agent.model.tool.ToolCategory;
import com.yovo.biz_agent.model.tool.ToolOrigin;

import java.util.Arrays;
import java.util.Objects;

/** 统一多模态内容块（文本、思考链、图像、音频转写、工具调用/结果、资源引用）。 */
public sealed interface ContentPart {

    record Text(@NonNull String text) implements ContentPart {
        public Text {
            Objects.requireNonNull(text, "text");
        }
    }

    record Reasoning(@NonNull String text, @Nullable String signature) implements ContentPart {
        public Reasoning(@NonNull String text) {
            this(text, null);
        }

        public Reasoning {
            Objects.requireNonNull(text, "text");
        }
    }

    record RedactedReasoning(@NonNull String data) implements ContentPart {
        public RedactedReasoning {
            Objects.requireNonNull(data, "data");
        }
    }

    record Image(@NonNull byte[] data, @NonNull String mimeType, long capturedAtMs) implements ContentPart {
        public Image {
            Objects.requireNonNull(data, "data");
            Objects.requireNonNull(mimeType, "mimeType");
            data = data.clone();
        }

        @Override
        @NonNull
        public byte[] data() {
            return data.clone();
        }

        @Override
        public boolean equals(Object o) {
            if (this == o) {
                return true;
            }
            if (!(o instanceof Image other)) {
                return false;
            }
            return capturedAtMs == other.capturedAtMs
                    && mimeType.equals(other.mimeType)
                    && Arrays.equals(data, other.data);
        }

        @Override
        public int hashCode() {
            int result = Arrays.hashCode(data);
            result = 31 * result + mimeType.hashCode();
            result = 31 * result + Long.hashCode(capturedAtMs);
            return result;
        }

        @Override
        @NonNull
        public String toString() {
            return "Image[bytes=" + data.length + ", mimeType=" + mimeType + ", capturedAtMs=" + capturedAtMs + "]";
        }
    }

    record AudioTranscript(@NonNull String transcript, boolean finalized) implements ContentPart {
        public AudioTranscript {
            Objects.requireNonNull(transcript, "transcript");
        }
    }

    record ToolInvocation(
            @NonNull String callId,
            @NonNull String toolName,
            @NonNull String argumentsJson,
            @Nullable String thoughtSignature) implements ContentPart {
        public ToolInvocation(
                @NonNull String callId,
                @NonNull String toolName,
                @NonNull String argumentsJson) {
            this(callId, toolName, argumentsJson, null);
        }

        public ToolInvocation {
            Objects.requireNonNull(callId, "callId");
            Objects.requireNonNull(toolName, "toolName");
            Objects.requireNonNull(argumentsJson, "argumentsJson");
        }
    }

    record ToolOutput(
            @NonNull String callId,
            @NonNull String toolName,
            @NonNull String resultJson,
            boolean error) implements ContentPart {
        public ToolOutput {
            Objects.requireNonNull(callId, "callId");
            Objects.requireNonNull(toolName, "toolName");
            Objects.requireNonNull(resultJson, "resultJson");
        }
    }

    /**
     * 结构化工具调用过程轨迹（对外收敛的单一真源，跨实时流、文本循环与持久化共享）：
     * 通过嵌套值对象 {@link Payload} / {@link FailureDetail} / {@link Metrics} 封装入参、出参、失败与耗时，
     * 严禁向模块外泄漏内部 16 态引擎状态或审批/卸载内部票据。
     */
    record ToolTrace(
            @NonNull String callId,
            @NonNull String toolName,
            @NonNull String displayName,
            @NonNull ToolCategory category,
            @NonNull ToolOrigin origin,
            @NonNull ToolTraceStatus status,
            @NonNull Payload payload,
            @Nullable FailureDetail failure,
            @NonNull Metrics metrics) implements ContentPart {

        /** 工具调用输入/输出载荷与可读摘要封装。 */
        public record Payload(
                @NonNull String argumentsJson,
                @Nullable String resultJson,
                @Nullable String summary) {
            public Payload {
                argumentsJson = argumentsJson == null || argumentsJson.isBlank() ? "{}" : argumentsJson;
            }

            @NonNull
            public static Payload inputOnly(@Nullable String argumentsJson) {
                return new Payload(argumentsJson == null || argumentsJson.isBlank() ? "{}" : argumentsJson, null, null);
            }
        }

        /** 结构化失败详情（仅失败态非空）。 */
        public record FailureDetail(
                @Nullable String code,
                @Nullable String message) {
        }

        /** 工具执行时序与重试指标。 */
        public record Metrics(
                long startedAtMs,
                long durationMs,
                int retryCount) {
            public Metrics {
                durationMs = Math.max(0L, durationMs);
                retryCount = Math.max(0, retryCount);
            }

            @NonNull
            public static Metrics started(long startedAtMs) {
                return new Metrics(startedAtMs, 0L, 0);
            }
        }

        public ToolTrace {
            Objects.requireNonNull(callId, "callId");
            Objects.requireNonNull(toolName, "toolName");
            Objects.requireNonNull(displayName, "displayName");
            Objects.requireNonNull(category, "category");
            Objects.requireNonNull(origin, "origin");
            Objects.requireNonNull(status, "status");
            Objects.requireNonNull(payload, "payload");
            Objects.requireNonNull(metrics, "metrics");
        }

        @NonNull
        public ToolTrace withStatus(
                @NonNull ToolTraceStatus nextStatus,
                long elapsedMs,
                int nextRetryCount) {
            return new ToolTrace(
                    callId, toolName, displayName, category, origin,
                    nextStatus,
                    payload,
                    failure,
                    new Metrics(
                            metrics.startedAtMs(),
                            Math.max(metrics.durationMs(), Math.max(0L, elapsedMs)),
                            Math.max(metrics.retryCount(), Math.max(0, nextRetryCount))));
        }
    }

    record DataRef(
            @NonNull String uri,
            @NonNull String mimeType,
            @Nullable String label) implements ContentPart {
        public DataRef {
            Objects.requireNonNull(uri, "uri");
            Objects.requireNonNull(mimeType, "mimeType");
        }
    }
}
