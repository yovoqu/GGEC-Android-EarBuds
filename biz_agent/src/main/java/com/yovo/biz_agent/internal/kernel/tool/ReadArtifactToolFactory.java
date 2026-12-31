package com.yovo.biz_agent.internal.kernel.tool;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.yovo.biz_agent.internal.port.ArtifactSpillPort;
import com.yovo.biz_agent.model.model.ModelCapability;
import com.yovo.biz_agent.model.tool.ToolAnnotations;
import com.yovo.biz_agent.model.tool.ToolCategory;
import com.yovo.biz_agent.model.tool.ToolError;
import com.yovo.biz_agent.model.tool.ToolExecutionClass;
import com.yovo.biz_agent.model.tool.ToolInvocationContext;
import com.yovo.biz_agent.model.tool.ToolOrigin;
import com.yovo.biz_agent.model.tool.ToolOutcome;
import com.yovo.biz_agent.model.tool.ToolRiskTier;
import com.yovo.biz_agent.model.tool.ToolSpec;
import com.yovo.biz_agent.spi.ToolExecutor;

import org.json.JSONException;
import org.json.JSONObject;

import java.util.Objects;
import java.util.Set;
import java.util.function.Consumer;

/**
 * 内置 {@code read_artifact} 工具构造器：供模型按字符偏移量分页回读当前会话被卸载至 {@link ArtifactSpillPort} 的大型工具输出，
 * 并严格校验 {@code uri.sessionId == context.sessionId()}，杜绝跨会话越权读取。
 */
public final class ReadArtifactToolFactory {

    public static final String TOOL_NAME = "read_artifact";
    public static final int DEFAULT_MAX_CHARS = 4_096;
    private static final String FILE_PREFIX = "artifact://file/";
    private static final String MEM_PREFIX = "artifact://mem/";

    private static final String SCHEMA_JSON = "{"
            + "\"type\":\"object\","
            + "\"properties\":{"
            + "\"uri\":{\"type\":\"string\",\"minLength\":1,\"description\":\"Artifact URI returned when a tool output was spilled\"},"
            + "\"offset\":{\"type\":\"integer\",\"minimum\":0,\"description\":\"Zero-based character offset to start reading from\"},"
            + "\"max_chars\":{\"type\":\"integer\",\"minimum\":1,\"maximum\":32768,\"description\":\"Maximum number of characters to return in this slice\"}"
            + "},"
            + "\"required\":[\"uri\"],"
            + "\"additionalProperties\":false"
            + "}";

    private static final String OUTPUT_SCHEMA_JSON = "{"
            + "\"type\":\"object\","
            + "\"properties\":{"
            + "\"ok\":{\"type\":\"boolean\"},"
            + "\"uri\":{\"type\":\"string\"},"
            + "\"offset\":{\"type\":\"integer\"},"
            + "\"returned_chars\":{\"type\":\"integer\"},"
            + "\"total_chars\":{\"type\":\"integer\"},"
            + "\"has_more\":{\"type\":\"boolean\"},"
            + "\"next_offset\":{\"type\":\"integer\"},"
            + "\"content\":{\"type\":\"string\"}"
            + "},"
            + "\"required\":[\"ok\",\"uri\",\"offset\",\"returned_chars\",\"total_chars\",\"has_more\",\"next_offset\",\"content\"]"
            + "}";

    private ReadArtifactToolFactory() {
    }

    @NonNull
    public static ToolExecutor create(@NonNull ArtifactSpillPort spillPort) {
        Objects.requireNonNull(spillPort, "spillPort");
        ToolSpec spec = new ToolSpec(
                TOOL_NAME,
                "Read a slice of a large spilled tool output artifact by URI and character offset.",
                SCHEMA_JSON,
                ToolCategory.AGENT_ORCHESTRATION,
                ToolExecutionClass.REFLEX_INLINE,
                ToolAnnotations.READ_ONLY_LOCAL,
                ToolOrigin.BUILTIN_CORE,
                ToolRiskTier.TIER_0_READ_ONLY,
                5_000L,
                Set.of(ModelCapability.TOOL_CALLING),
                "读取上下文归档",
                OUTPUT_SCHEMA_JSON,
                true);

        return new ToolExecutor() {
            @NonNull
            @Override
            public ToolSpec spec() {
                return spec;
            }

            @Override
            public void execute(
                    @NonNull ToolInvocationContext context,
                    @NonNull String argumentsJson,
                    @NonNull Consumer<ToolOutcome> callback) {
                try {
                    JSONObject args = new JSONObject(argumentsJson);
                    String uri = args.optString("uri", "");
                    int offset = args.optInt("offset", 0);
                    int maxChars = args.optInt("max_chars", DEFAULT_MAX_CHARS);

                    String uriSession = extractSessionSegment(uri);
                    String expectedSession = ToolNamespaceResolver.sanitizeSegment(context.sessionId());
                    if (uriSession == null || !expectedSession.equals(uriSession)) {
                        callback.accept(new ToolOutcome.Failure(ToolError.policyDenied(
                                "ARTIFACT_ACCESS_DENIED",
                                "Cross-session or invalid artifact URI is not permitted")));
                        return;
                    }

                    ArtifactSpillPort.ArtifactSlice slice = spillPort.readSliceDetailed(uri, offset, maxChars);
                    if (slice == null) {
                        callback.accept(new ToolOutcome.Failure(ToolError.precondition(
                                "ARTIFACT_NOT_FOUND",
                                "Artifact not found for uri: " + uri)));
                        return;
                    }
                    JSONObject out = new JSONObject();
                    out.put("ok", true);
                    out.put("uri", slice.uri());
                    out.put("offset", slice.offset());
                    out.put("returned_chars", slice.content().length());
                    out.put("total_chars", slice.totalChars());
                    out.put("has_more", slice.hasMore());
                    out.put("next_offset", slice.nextOffset());
                    out.put("content", slice.content());
                    callback.accept(ToolOutcome.Respond.json(out.toString()));
                } catch (JSONException ex) {
                    callback.accept(new ToolOutcome.Failure(ToolError.validation(
                            "INVALID_ARGUMENTS",
                            "Failed to parse read_artifact arguments: " + ex.getMessage())));
                }
            }
        };
    }

    @Nullable
    static String extractSessionSegment(@NonNull String uri) {
        String rel;
        if (uri.startsWith(FILE_PREFIX)) {
            rel = uri.substring(FILE_PREFIX.length());
        } else if (uri.startsWith(MEM_PREFIX)) {
            rel = uri.substring(MEM_PREFIX.length());
        } else {
            return null;
        }
        if (rel.isEmpty() || rel.contains("..") || rel.contains("\\") || rel.startsWith("/")) {
            return null;
        }
        int slash = rel.indexOf('/');
        if (slash <= 0 || slash == rel.length() - 1) {
            return null;
        }
        return rel.substring(0, slash);
    }
}
