package com.yovo.biz_agent.internal.kernel.tool;

import androidx.annotation.NonNull;

import com.yovo.biz_agent.internal.port.ArtifactSpillPort;
import com.yovo.biz_agent.model.tool.ToolAnnotations;
import com.yovo.biz_agent.model.tool.ToolCategory;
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
 * 内置 {@code read_artifact} 工具构造器：供模型按字符偏移量分页回读被卸载至 {@link ArtifactSpillPort} 的大型工具输出。
 */
public final class ReadArtifactToolFactory {

    public static final String TOOL_NAME = "read_artifact";
    public static final int DEFAULT_MAX_CHARS = 4_096;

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
                Set.of());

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
                    ArtifactSpillPort.ArtifactSlice slice = spillPort.readSliceDetailed(uri, offset, maxChars);
                    if (slice == null) {
                        callback.accept(new ToolOutcome.Failure(
                                "ARTIFACT_NOT_FOUND",
                                "Artifact not found for uri: " + uri));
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
                    callback.accept(new ToolOutcome.Failure(
                            "INVALID_ARGUMENTS",
                            "Failed to parse read_artifact arguments: " + ex.getMessage()));
                }
            }
        };
    }
}
