package com.yovo.biz_agent.model.session;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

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
