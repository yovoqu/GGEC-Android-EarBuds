package com.yovo.biz_agent.internal.kernel.memory;

import androidx.annotation.NonNull;

import com.yovo.biz_agent.internal.port.AgentClock;
import com.yovo.biz_agent.internal.port.MemoryService;
import com.yovo.biz_agent.model.memory.MemoryCategory;
import com.yovo.biz_agent.model.memory.MemoryFact;
import com.yovo.biz_agent.model.memory.MemoryHit;
import com.yovo.biz_agent.model.memory.MemoryQuery;
import com.yovo.biz_agent.model.memory.MemoryScope;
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

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import java.util.function.Consumer;

/** 平台基座内置记忆工具集（归属 {@link ToolCategory#COGNITION_MEMORY}，仅在记忆开启时动态挂载）。 */
public final class MemoryTools {

    public static final String TOOL_RECALL = "recall_memory";
    public static final String TOOL_SAVE = "save_memory";
    public static final String TOOL_FORGET = "forget_memory";
    public static final String TOOL_UPDATE_CORE = "update_core_memory";
    public static final String TOOL_APPEND_CORE = "append_core_memory";

    private static final String RECALL_INPUT_SCHEMA = "{"
            + "\"type\":\"object\","
            + "\"properties\":{"
            + "\"query\":{\"type\":\"string\",\"minLength\":1,\"description\":\"Natural language query or keywords to search long-term memory\"},"
            + "\"top_k\":{\"type\":\"integer\",\"minimum\":1,\"maximum\":10,\"description\":\"Maximum number of memory hits to return (1-10, default 5)\"},"
            + "\"as_of_timestamp_ms\":{\"type\":\"integer\",\"minimum\":0,\"description\":\"Optional epoch millisecond timestamp for point-in-time bi-temporal recall\"}"
            + "},"
            + "\"required\":[\"query\"],"
            + "\"additionalProperties\":false"
            + "}";

    private static final String RECALL_OUTPUT_SCHEMA = "{"
            + "\"type\":\"object\","
            + "\"properties\":{"
            + "\"hits\":{\"type\":\"array\",\"items\":{\"type\":\"object\",\"properties\":{"
            + "\"id\":{\"type\":\"string\"},"
            + "\"title\":{\"type\":\"string\"},"
            + "\"category\":{\"type\":\"string\"},"
            + "\"content\":{\"type\":\"string\"},"
            + "\"lifecycle_state\":{\"type\":\"string\"},"
            + "\"subject\":{\"type\":\"string\"},"
            + "\"predicate\":{\"type\":\"string\"},"
            + "\"object_value\":{\"type\":\"string\"}"
            + "},\"required\":[\"id\",\"title\",\"category\",\"content\",\"lifecycle_state\"]}}"
            + "},"
            + "\"required\":[\"hits\"]"
            + "}";

    private static final String SAVE_INPUT_SCHEMA = "{"
            + "\"type\":\"object\","
            + "\"properties\":{"
            + "\"title\":{\"type\":\"string\",\"minLength\":1,\"description\":\"Short descriptive title for the memory fact\"},"
            + "\"content\":{\"type\":\"string\",\"minLength\":1,\"description\":\"Concise statement of the user preference, profile fact, event, or procedural rule\"},"
            + "\"category\":{\"type\":\"string\",\"enum\":[\"PROFILE\",\"PREFERENCE\",\"FACT\",\"EVENT\",\"RULE\",\"PROCEDURAL\"],\"description\":\"Memory category (default FACT)\"},"
            + "\"subject\":{\"type\":\"string\",\"minLength\":1,\"description\":\"Optional entity subject for structured triple conflict resolution\"},"
            + "\"predicate\":{\"type\":\"string\",\"minLength\":1,\"description\":\"Optional relation predicate for structured triple conflict resolution\"},"
            + "\"object_value\":{\"type\":\"string\",\"minLength\":1,\"description\":\"Optional value for structured triple conflict resolution\"},"
            + "\"tags\":{\"type\":\"array\",\"maxItems\":10,\"items\":{\"type\":\"string\",\"minLength\":1},\"description\":\"Optional searchable tags\"}"
            + "},"
            + "\"required\":[\"title\",\"content\"],"
            + "\"additionalProperties\":false"
            + "}";

    private static final String SAVE_OUTPUT_SCHEMA = "{"
            + "\"type\":\"object\","
            + "\"properties\":{"
            + "\"saved\":{\"type\":\"boolean\"},"
            + "\"outcome\":{\"type\":\"string\"},"
            + "\"fact_id\":{\"type\":\"string\"}"
            + "},"
            + "\"required\":[\"saved\",\"fact_id\"]"
            + "}";

    private static final String FORGET_INPUT_SCHEMA = "{"
            + "\"type\":\"object\","
            + "\"properties\":{"
            + "\"fact_id\":{\"type\":\"string\",\"minLength\":1,\"description\":\"Exact memory fact ID to delete. Provide either fact_id or topic (at least one is required; fact_id takes precedence when both are given).\"},"
            + "\"topic\":{\"type\":\"string\",\"minLength\":1,\"description\":\"Topic or entity keyword to cascade-forget matching memories. Provide either fact_id or topic (at least one is required).\"}"
            + "},"
            + "\"additionalProperties\":false"
            + "}";

    private static final String FORGET_OUTPUT_SCHEMA = "{"
            + "\"type\":\"object\","
            + "\"properties\":{"
            + "\"deleted\":{\"type\":\"boolean\"},"
            + "\"forgotten\":{\"type\":\"boolean\"},"
            + "\"fact_id\":{\"type\":\"string\"},"
            + "\"topic\":{\"type\":\"string\"},"
            + "\"forgotten_fact_count\":{\"type\":\"integer\"},"
            + "\"removed_relation_count\":{\"type\":\"integer\"}"
            + "},"
            + "\"required\":[\"deleted\",\"forgotten\"]"
            + "}";

    private static final String UPDATE_CORE_INPUT_SCHEMA = "{"
            + "\"type\":\"object\","
            + "\"properties\":{"
            + "\"key\":{\"type\":\"string\",\"enum\":[\"SOUL\",\"USER\",\"ACTIVE_CONTEXT\"],\"description\":\"Target core memory block key\"},"
            + "\"content\":{\"type\":\"string\",\"minLength\":1,\"description\":\"Full replacement text for the core memory block\"}"
            + "},"
            + "\"required\":[\"key\",\"content\"],"
            + "\"additionalProperties\":false"
            + "}";

    private static final String UPDATE_CORE_OUTPUT_SCHEMA = "{"
            + "\"type\":\"object\","
            + "\"properties\":{"
            + "\"updated\":{\"type\":\"boolean\"},"
            + "\"key\":{\"type\":\"string\"}"
            + "},"
            + "\"required\":[\"updated\",\"key\"]"
            + "}";

    private static final String APPEND_CORE_INPUT_SCHEMA = "{"
            + "\"type\":\"object\","
            + "\"properties\":{"
            + "\"key\":{\"type\":\"string\",\"enum\":[\"SOUL\",\"USER\",\"ACTIVE_CONTEXT\"],\"description\":\"Target core memory block key\"},"
            + "\"addition\":{\"type\":\"string\",\"minLength\":1,\"description\":\"Concise line to append to the core memory block\"}"
            + "},"
            + "\"required\":[\"key\",\"addition\"],"
            + "\"additionalProperties\":false"
            + "}";

    private static final String APPEND_CORE_OUTPUT_SCHEMA = "{"
            + "\"type\":\"object\","
            + "\"properties\":{"
            + "\"appended\":{\"type\":\"boolean\"},"
            + "\"key\":{\"type\":\"string\"}"
            + "},"
            + "\"required\":[\"appended\",\"key\"]"
            + "}";

    private MemoryTools() {
    }

    @NonNull
    public static List<ToolExecutor> createAll(
            @NonNull MemoryService memoryService,
            @NonNull AgentClock clock) {
        Objects.requireNonNull(memoryService, "memoryService");
        Objects.requireNonNull(clock, "clock");
        return List.of(
                recallTool(memoryService),
                saveTool(memoryService, clock),
                forgetTool(memoryService),
                updateCoreTool(memoryService),
                appendCoreTool(memoryService));
    }

    private static ToolExecutor recallTool(MemoryService memoryService) {
        ToolSpec spec = new ToolSpec(
                TOOL_RECALL,
                "Search the user's local long-term memory for relevant preferences, past events, procedural habits, or historical facts.",
                RECALL_INPUT_SCHEMA,
                ToolCategory.COGNITION_MEMORY,
                ToolExecutionClass.INTERACTIVE_TURN,
                ToolAnnotations.READ_ONLY_LOCAL,
                ToolOrigin.BUILTIN_CORE,
                ToolRiskTier.TIER_0_READ_ONLY,
                5_000L,
                Set.of(ModelCapability.TOOL_CALLING),
                "检索长期记忆",
                RECALL_OUTPUT_SCHEMA,
                true);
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
                    if (query.isEmpty()) {
                        callback.accept(new ToolOutcome.Failure(ToolError.validation(
                                "INVALID_ARGUMENTS", "query must not be blank")));
                        return;
                    }
                    int topK = Math.max(1, Math.min(10, args.optInt("top_k", 5)));
                    Long asOf = args.has("as_of_timestamp_ms") && !args.isNull("as_of_timestamp_ms")
                            ? args.optLong("as_of_timestamp_ms")
                            : null;
                    List<MemoryHit> hits = memoryService.retrieve(new MemoryQuery(
                            query,
                            null,
                            Set.of(MemoryScope.GLOBAL, MemoryScope.agentPrivate(context.agentId())),
                            topK,
                            true,
                            asOf));
                    JSONArray arr = new JSONArray();
                    for (MemoryHit h : hits) {
                        JSONObject o = new JSONObject();
                        o.put("id", h.fact().id());
                        o.put("title", h.fact().title());
                        o.put("category", h.fact().category().name());
                        o.put("content", h.fact().content());
                        o.put("lifecycle_state", h.fact().lifecycleState().name());
                        if (h.fact().hasTriple()) {
                            o.put("subject", h.fact().subject());
                            o.put("predicate", h.fact().predicate());
                            o.put("object_value", h.fact().objectValue());
                        }
                        arr.put(o);
                    }
                    callback.accept(ToolOutcome.Respond.json(new JSONObject().put("hits", arr).toString()));
                } catch (JSONException ex) {
                    callback.accept(new ToolOutcome.Failure(ToolError.validation(
                            "INVALID_ARGUMENTS", ex.getMessage() != null ? ex.getMessage() : "Malformed JSON arguments")));
                }
            }
        };
    }

    private static ToolExecutor saveTool(MemoryService memoryService, AgentClock clock) {
        ToolSpec spec = new ToolSpec(
                TOOL_SAVE,
                "Save an explicit user fact, preference, procedural rule, or reminder to local long-term memory with bi-temporal conflict resolution.",
                SAVE_INPUT_SCHEMA,
                ToolCategory.COGNITION_MEMORY,
                ToolExecutionClass.INTERACTIVE_TURN,
                ToolAnnotations.STATE_MUTATING_LOCAL,
                ToolOrigin.BUILTIN_CORE,
                ToolRiskTier.TIER_1_STATE_MUTATING,
                5_000L,
                Set.of(ModelCapability.TOOL_CALLING),
                "保存长期记忆",
                SAVE_OUTPUT_SCHEMA,
                false);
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
                        callback.accept(new ToolOutcome.Failure(ToolError.validation(
                                "INVALID_ARGUMENTS", "title and content are required")));
                        return;
                    }
                    MemoryCategory category = MemoryCategory.FACT;
                    if (args.has("category") && !args.isNull("category")) {
                        String rawCat = args.optString("category", "FACT").trim().toUpperCase(Locale.ROOT);
                        try {
                            category = MemoryCategory.valueOf(rawCat);
                        } catch (IllegalArgumentException invalidCat) {
                            callback.accept(new ToolOutcome.Failure(ToolError.validation(
                                    "INVALID_ARGUMENTS", "Unsupported memory category: " + rawCat)));
                            return;
                        }
                    }
                    List<String> tags = new ArrayList<>();
                    JSONArray tagArr = args.optJSONArray("tags");
                    if (tagArr != null) {
                        for (int i = 0; i < tagArr.length(); i++) {
                            String t = tagArr.optString(i, "").trim();
                            if (!t.isEmpty()) {
                                tags.add(t);
                            }
                        }
                    }
                    String subject = args.optString("subject", "").trim();
                    String predicate = args.optString("predicate", "").trim();
                    String objectValue = args.optString("object_value", "").trim();

                    if (memoryService instanceof DefaultMemoryService dms) {
                        BiTemporalConflictResolver.ResolutionResult res = dms.saveFactChecked(
                                MemoryScope.GLOBAL,
                                category,
                                title,
                                content,
                                tags,
                                List.of(),
                                0.8,
                                null,
                                subject,
                                predicate,
                                objectValue);
                        if (!res.isCommitted() || res.committedFact() == null) {
                            String details = new JSONObject()
                                    .put("outcome", res.outcome().name())
                                    .put("reason", "rejected_by_policy")
                                    .put("detail", res.reason())
                                    .toString();
                            callback.accept(new ToolOutcome.Failure(ToolError.policyDenied(
                                    "MEMORY_POLICY_REJECTED",
                                    "Memory entry rejected by policy: " + res.reason(),
                                    "Do not persist secrets, sensitive credentials, low-signal noise, or write when memory is disabled.",
                                    details)));
                            return;
                        }
                        JSONObject out = new JSONObject()
                                .put("saved", true)
                                .put("outcome", res.outcome().name())
                                .put("fact_id", res.committedFact().id());
                        callback.accept(ToolOutcome.Respond.json(out.toString()));
                        return;
                    }

                    if (!memoryService.isEnabled()) {
                        String details = new JSONObject()
                                .put("reason", "rejected_by_policy")
                                .put("detail", "memory_disabled")
                                .toString();
                        callback.accept(new ToolOutcome.Failure(ToolError.policyDenied(
                                "MEMORY_POLICY_REJECTED",
                                "Memory is currently disabled by user settings.",
                                "Inform the user that long-term memory is disabled and was not saved.",
                                details)));
                        return;
                    }

                    MemoryFact saved = memoryService.saveFact(
                            MemoryScope.GLOBAL, category, title, content, tags, List.of(), 0.8, null);
                    callback.accept(ToolOutcome.Respond.json(
                            new JSONObject()
                                    .put("saved", true)
                                    .put("outcome", "ACTIVATED")
                                    .put("fact_id", saved.id())
                                    .toString()));
                } catch (JSONException ex) {
                    callback.accept(new ToolOutcome.Failure(ToolError.validation(
                            "INVALID_ARGUMENTS", ex.getMessage() != null ? ex.getMessage() : "Malformed JSON arguments")));
                }
            }
        };
    }

    private static ToolExecutor forgetTool(MemoryService memoryService) {
        ToolSpec spec = new ToolSpec(
                TOOL_FORGET,
                "Forget a specific memory fact by ID or cascade-forget all memories matching a topic or entity. Must provide at least one of fact_id or topic.",
                FORGET_INPUT_SCHEMA,
                ToolCategory.COGNITION_MEMORY,
                ToolExecutionClass.INTERACTIVE_TURN,
                ToolAnnotations.STATE_MUTATING_LOCAL,
                ToolOrigin.BUILTIN_CORE,
                ToolRiskTier.TIER_1_STATE_MUTATING,
                5_000L,
                Set.of(ModelCapability.TOOL_CALLING),
                "删除记忆",
                FORGET_OUTPUT_SCHEMA,
                false);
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
                    String factId = args.optString("fact_id", "").trim();
                    String topic = args.optString("topic", "").trim();
                    if (factId.isEmpty() && topic.isEmpty()) {
                        callback.accept(new ToolOutcome.Failure(ToolError.validation(
                                "INVALID_ARGUMENTS", "fact_id or topic is required")));
                        return;
                    }
                    if (!factId.isEmpty()) {
                        boolean deleted;
                        if (memoryService instanceof DefaultMemoryService dms) {
                            deleted = dms.deleteFactChecked(factId);
                        } else {
                            boolean existed = false;
                            for (MemoryFact f : memoryService.listActiveFacts(null)) {
                                if (factId.equals(f.id())) {
                                    existed = true;
                                    break;
                                }
                            }
                            memoryService.deleteFact(factId);
                            deleted = existed;
                        }
                        callback.accept(ToolOutcome.Respond.json(
                                new JSONObject()
                                        .put("deleted", deleted)
                                        .put("forgotten", deleted)
                                        .put("fact_id", factId)
                                        .toString()));
                        return;
                    }
                    if (memoryService instanceof DefaultMemoryService dms) {
                        BiTemporalConflictResolver.ForgetReport report = dms.forgetByTopic(topic);
                        boolean anyDeleted = report.forgottenFactCount() > 0 || report.removedRelationCount() > 0;
                        callback.accept(ToolOutcome.Respond.json(
                                new JSONObject()
                                        .put("deleted", anyDeleted)
                                        .put("forgotten", anyDeleted)
                                        .put("topic", topic)
                                        .put("forgotten_fact_count", report.forgottenFactCount())
                                        .put("removed_relation_count", report.removedRelationCount())
                                        .toString()));
                        return;
                    }
                    int removed = memoryService.forgetFactsByTopic(topic);
                    if (removed > 0) {
                        callback.accept(ToolOutcome.Respond.json(
                                new JSONObject()
                                        .put("deleted", true)
                                        .put("forgotten", true)
                                        .put("topic", topic)
                                        .put("forgotten_fact_count", removed)
                                        .put("removed_relation_count", 0)
                                        .toString()));
                        return;
                    }
                    callback.accept(new ToolOutcome.Failure(ToolError.precondition(
                            "UNSUPPORTED", "Topic cascade forget requires DefaultMemoryService")));
                } catch (JSONException ex) {
                    callback.accept(new ToolOutcome.Failure(ToolError.validation(
                            "INVALID_ARGUMENTS", ex.getMessage() != null ? ex.getMessage() : "Malformed JSON arguments")));
                }
            }
        };
    }

    private static ToolExecutor updateCoreTool(MemoryService memoryService) {
        ToolSpec spec = new ToolSpec(
                TOOL_UPDATE_CORE,
                "Update a pinned core memory block (SOUL, USER, or ACTIVE_CONTEXT).",
                UPDATE_CORE_INPUT_SCHEMA,
                ToolCategory.COGNITION_MEMORY,
                ToolExecutionClass.INTERACTIVE_TURN,
                ToolAnnotations.STATE_MUTATING_LOCAL,
                ToolOrigin.BUILTIN_CORE,
                ToolRiskTier.TIER_1_STATE_MUTATING,
                5_000L,
                Set.of(ModelCapability.TOOL_CALLING),
                "更新个人记忆",
                UPDATE_CORE_OUTPUT_SCHEMA,
                false);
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
                    if (key.isEmpty() || content.isEmpty()) {
                        callback.accept(new ToolOutcome.Failure(ToolError.validation(
                                "INVALID_ARGUMENTS", "key and content are required")));
                        return;
                    }
                    if (!memoryService.isEnabled()) {
                        callback.accept(new ToolOutcome.Failure(ToolError.policyDenied(
                                "MEMORY_POLICY_REJECTED", "Memory is currently disabled.")));
                        return;
                    }
                    memoryService.updateCoreBlock(key, content, 1_600);
                    callback.accept(ToolOutcome.Respond.json(
                            new JSONObject().put("updated", true).put("key", key).toString()));
                } catch (JSONException ex) {
                    callback.accept(new ToolOutcome.Failure(ToolError.validation(
                            "INVALID_ARGUMENTS", ex.getMessage() != null ? ex.getMessage() : "Malformed JSON arguments")));
                }
            }
        };
    }

    private static ToolExecutor appendCoreTool(MemoryService memoryService) {
        ToolSpec spec = new ToolSpec(
                TOOL_APPEND_CORE,
                "Append a concise preference or fact to a core memory block (SOUL, USER, or ACTIVE_CONTEXT) without overwriting existing lines.",
                APPEND_CORE_INPUT_SCHEMA,
                ToolCategory.COGNITION_MEMORY,
                ToolExecutionClass.INTERACTIVE_TURN,
                ToolAnnotations.STATE_MUTATING_LOCAL,
                ToolOrigin.BUILTIN_CORE,
                ToolRiskTier.TIER_1_STATE_MUTATING,
                5_000L,
                Set.of(ModelCapability.TOOL_CALLING),
                "补充个人记忆",
                APPEND_CORE_OUTPUT_SCHEMA,
                false);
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
                        callback.accept(new ToolOutcome.Failure(ToolError.validation(
                                "INVALID_ARGUMENTS", "key and addition are required")));
                        return;
                    }
                    if (!memoryService.isEnabled()) {
                        callback.accept(new ToolOutcome.Failure(ToolError.policyDenied(
                                "MEMORY_POLICY_REJECTED", "Memory is currently disabled.")));
                        return;
                    }
                    memoryService.appendCoreBlock(key, addition, 1_600);
                    callback.accept(ToolOutcome.Respond.json(
                            new JSONObject().put("appended", true).put("key", key).toString()));
                } catch (JSONException ex) {
                    callback.accept(new ToolOutcome.Failure(ToolError.validation(
                            "INVALID_ARGUMENTS", ex.getMessage() != null ? ex.getMessage() : "Malformed JSON arguments")));
                }
            }
        };
    }
}
