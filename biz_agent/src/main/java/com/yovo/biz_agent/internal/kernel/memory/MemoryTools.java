package com.yovo.biz_agent.internal.kernel.memory;

import androidx.annotation.NonNull;

import com.yovo.biz_agent.internal.port.MemoryService;
import com.yovo.biz_agent.model.memory.MemoryCategory;
import com.yovo.biz_agent.model.memory.MemoryFact;
import com.yovo.biz_agent.model.memory.MemoryHit;
import com.yovo.biz_agent.model.memory.MemoryQuery;
import com.yovo.biz_agent.model.memory.MemoryScope;
import com.yovo.biz_agent.model.model.ModelCapability;
import com.yovo.biz_agent.model.tool.ToolAnnotations;
import com.yovo.biz_agent.model.tool.ToolCategory;
import com.yovo.biz_agent.model.tool.ToolExecutionClass;
import com.yovo.biz_agent.model.tool.ToolInvocationContext;
import com.yovo.biz_agent.model.tool.ToolOrigin;
import com.yovo.biz_agent.model.tool.ToolOutcome;
import com.yovo.biz_agent.model.tool.ToolRiskTier;
import com.yovo.biz_agent.model.tool.ToolSpec;
import com.yovo.biz_agent.spi.ToolExecutor;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.function.Consumer;

/** 平台基座内置记忆工具集（归属 {@link ToolCategory#COGNITION_MEMORY}，仅在记忆开启时动态挂载）。 */
public final class MemoryTools {

    public static final String TOOL_RECALL = "recall_memory";
    public static final String TOOL_SAVE = "save_memory";
    public static final String TOOL_UPDATE_CORE = "update_core_memory";
    public static final String TOOL_APPEND_CORE = "append_core_memory";

    private MemoryTools() {
    }

    @NonNull
    public static List<ToolExecutor> createAll(@NonNull MemoryService memoryService) {
        Objects.requireNonNull(memoryService, "memoryService");
        return List.of(
                recallTool(memoryService),
                saveTool(memoryService),
                updateCoreTool(memoryService),
                appendCoreTool(memoryService));
    }

    private static ToolExecutor recallTool(MemoryService memoryService) {
        ToolSpec spec = new ToolSpec(
                TOOL_RECALL,
                "Search the user's local long-term memory for relevant preferences, past events, or facts.",
                "{\"type\":\"object\",\"properties\":{\"query\":{\"type\":\"string\"},\"top_k\":{\"type\":\"integer\"}},\"required\":[\"query\"]}",
                ToolCategory.COGNITION_MEMORY,
                ToolExecutionClass.INTERACTIVE_TURN,
                ToolAnnotations.READ_ONLY_LOCAL,
                ToolOrigin.BUILTIN_CORE,
                ToolRiskTier.TIER_0_READ_ONLY,
                5_000L,
                Set.of(ModelCapability.TOOL_CALLING));
        return new ToolExecutor() {
            @NonNull
            @Override
            public ToolSpec spec() {
                return spec;
            }

            @Override
            public void execute(@NonNull ToolInvocationContext context,
                                @NonNull String argumentsJson,
                                @NonNull Consumer<ToolOutcome> callback) {
                try {
                    JSONObject args = new JSONObject(argumentsJson);
                    String query = args.optString("query", "").trim();
                    int topK = Math.max(1, Math.min(10, args.optInt("top_k", 5)));
                    List<MemoryHit> hits = memoryService.retrieve(new MemoryQuery(
                            query,
                            null,
                            Set.of(MemoryScope.GLOBAL, MemoryScope.agentPrivate(context.agentId())),
                            topK,
                            true));
                    JSONArray arr = new JSONArray();
                    for (MemoryHit h : hits) {
                        JSONObject o = new JSONObject();
                        o.put("id", h.fact().id());
                        o.put("title", h.fact().title());
                        o.put("category", h.fact().category().name());
                        o.put("content", h.fact().content());
                        arr.put(o);
                    }
                    callback.accept(ToolOutcome.Respond.json(new JSONObject().put("hits", arr).toString()));
                } catch (JSONException ex) {
                    callback.accept(new ToolOutcome.Failure("INVALID_ARGS", ex.getMessage() != null ? ex.getMessage() : "bad json"));
                }
            }
        };
    }

    private static ToolExecutor saveTool(MemoryService memoryService) {
        ToolSpec spec = new ToolSpec(
                TOOL_SAVE,
                "Save an explicit user fact, preference, or reminder to local long-term memory.",
                "{\"type\":\"object\",\"properties\":{\"title\":{\"type\":\"string\"},\"content\":{\"type\":\"string\"},\"category\":{\"type\":\"string\"},\"tags\":{\"type\":\"array\",\"items\":{\"type\":\"string\"}}},\"required\":[\"title\",\"content\"]}",
                ToolCategory.COGNITION_MEMORY,
                ToolExecutionClass.INTERACTIVE_TURN,
                ToolAnnotations.STATE_MUTATING_LOCAL,
                ToolOrigin.BUILTIN_CORE,
                ToolRiskTier.TIER_1_STATE_MUTATING,
                5_000L,
                Set.of(ModelCapability.TOOL_CALLING));
        return new ToolExecutor() {
            @NonNull
            @Override
            public ToolSpec spec() {
                return spec;
            }

            @Override
            public void execute(@NonNull ToolInvocationContext context,
                                @NonNull String argumentsJson,
                                @NonNull Consumer<ToolOutcome> callback) {
                try {
                    JSONObject args = new JSONObject(argumentsJson);
                    String title = args.optString("title", "").trim();
                    String content = args.optString("content", "").trim();
                    if (title.isEmpty() || content.isEmpty()) {
                        callback.accept(new ToolOutcome.Failure("INVALID_ARGS", "title and content are required"));
                        return;
                    }
                    MemoryCategory category = MemoryCategory.FACT;
                    try {
                        category = MemoryCategory.valueOf(args.optString("category", "FACT").toUpperCase());
                    } catch (IllegalArgumentException ignored) {
                    }
                    List<String> tags = new ArrayList<>();
                    JSONArray tagArr = args.optJSONArray("tags");
                    if (tagArr != null) {
                        for (int i = 0; i < tagArr.length(); i++) {
                            tags.add(tagArr.optString(i, ""));
                        }
                    }
                    MemoryFact saved = memoryService.saveFact(
                            MemoryScope.GLOBAL, category, title, content, tags, List.of(), 0.8, context.sessionId());
                    callback.accept(ToolOutcome.Respond.json(
                            new JSONObject().put("saved", true).put("fact_id", saved.id()).toString()));
                } catch (JSONException ex) {
                    callback.accept(new ToolOutcome.Failure("INVALID_ARGS", ex.getMessage() != null ? ex.getMessage() : "bad json"));
                }
            }
        };
    }

    private static ToolExecutor updateCoreTool(MemoryService memoryService) {
        ToolSpec spec = new ToolSpec(
                TOOL_UPDATE_CORE,
                "Update a pinned core memory block (such as USER or ACTIVE_CONTEXT).",
                "{\"type\":\"object\",\"properties\":{\"key\":{\"type\":\"string\"},\"content\":{\"type\":\"string\"}},\"required\":[\"key\",\"content\"]}",
                ToolCategory.COGNITION_MEMORY,
                ToolExecutionClass.INTERACTIVE_TURN,
                ToolAnnotations.STATE_MUTATING_LOCAL,
                ToolOrigin.BUILTIN_CORE,
                ToolRiskTier.TIER_1_STATE_MUTATING,
                5_000L,
                Set.of(ModelCapability.TOOL_CALLING));
        return new ToolExecutor() {
            @NonNull
            @Override
            public ToolSpec spec() {
                return spec;
            }

            @Override
            public void execute(@NonNull ToolInvocationContext context,
                                @NonNull String argumentsJson,
                                @NonNull Consumer<ToolOutcome> callback) {
                try {
                    JSONObject args = new JSONObject(argumentsJson);
                    String key = args.optString("key", "").trim();
                    String content = args.optString("content", "").trim();
                    if (key.isEmpty()) {
                        callback.accept(new ToolOutcome.Failure("INVALID_ARGS", "key is required"));
                        return;
                    }
                    memoryService.updateCoreBlock(key, content, 1_600);
                    callback.accept(ToolOutcome.Respond.json(
                            new JSONObject().put("updated", true).put("key", key).toString()));
                } catch (JSONException ex) {
                    callback.accept(new ToolOutcome.Failure("INVALID_ARGS", ex.getMessage() != null ? ex.getMessage() : "bad json"));
                }
            }
        };
    }

    private static ToolExecutor appendCoreTool(MemoryService memoryService) {
        ToolSpec spec = new ToolSpec(
                TOOL_APPEND_CORE,
                "Append a concise preference or fact to a core memory block (SOUL, USER, or ACTIVE_CONTEXT) without overwriting existing lines.",
                "{\"type\":\"object\",\"properties\":{\"key\":{\"type\":\"string\",\"description\":\"SOUL, USER, or ACTIVE_CONTEXT\"},\"addition\":{\"type\":\"string\"}},\"required\":[\"key\",\"addition\"]}",
                ToolCategory.COGNITION_MEMORY,
                ToolExecutionClass.INTERACTIVE_TURN,
                ToolAnnotations.STATE_MUTATING_LOCAL,
                ToolOrigin.BUILTIN_CORE,
                ToolRiskTier.TIER_1_STATE_MUTATING,
                5_000L,
                Set.of(ModelCapability.TOOL_CALLING));
        return new ToolExecutor() {
            @NonNull
            @Override
            public ToolSpec spec() {
                return spec;
            }

            @Override
            public void execute(@NonNull ToolInvocationContext context,
                                @NonNull String argumentsJson,
                                @NonNull Consumer<ToolOutcome> callback) {
                try {
                    JSONObject args = new JSONObject(argumentsJson);
                    String key = args.optString("key", "").trim();
                    String addition = args.optString("addition", "").trim();
                    if (key.isEmpty() || addition.isEmpty()) {
                        callback.accept(new ToolOutcome.Failure("INVALID_ARGS", "key and addition are required"));
                        return;
                    }
                    memoryService.appendCoreBlock(key, addition, 1_600);
                    callback.accept(ToolOutcome.Respond.json(
                            new JSONObject().put("appended", true).put("key", key).toString()));
                } catch (JSONException ex) {
                    callback.accept(new ToolOutcome.Failure("INVALID_ARGS", ex.getMessage() != null ? ex.getMessage() : "bad json"));
                }
            }
        };
    }
}
