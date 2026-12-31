package com.yovo.biz_agent.internal.kernel.mcp;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.yovo.biz_agent.model.mcp.McpElicitationRequest;
import com.yovo.biz_agent.model.mcp.McpElicitationResponse;
import com.yovo.biz_agent.model.mcp.McpPromptDefinition;
import com.yovo.biz_agent.model.mcp.McpPromptMessage;
import com.yovo.biz_agent.model.mcp.McpResourceDefinition;
import com.yovo.biz_agent.model.mcp.McpResourceTemplate;
import com.yovo.biz_agent.model.mcp.McpSamplingRequest;
import com.yovo.biz_agent.model.mcp.McpSamplingResponse;
import com.yovo.biz_agent.model.mcp.McpServerCapabilities;
import com.yovo.biz_agent.model.mcp.McpToolDefinition;
import com.yovo.biz_agent.model.session.ContentPart;
import com.yovo.biz_agent.model.tool.ToolAnnotations;
import com.yovo.biz_agent.model.tool.ToolSpec;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;

/**
 * 纯 Java 21 MCP 2025 ({@code 2025-11-25} & {@code 2025-03-26}) JSON-RPC 2.0 完整编解码器。
 */
public final class McpProtocolCodec {

    public static final String JSONRPC_VERSION = "2.0";

    public static final String METHOD_INITIALIZE = "initialize";
    public static final String METHOD_NOTIFICATIONS_INITIALIZED = "notifications/initialized";
    public static final String METHOD_NOTIFICATIONS_CANCELLED = "notifications/cancelled";
    public static final String METHOD_PING = "ping";
    public static final String METHOD_TOOLS_LIST = "tools/list";
    public static final String METHOD_TOOLS_CALL = "tools/call";
    public static final String METHOD_RESOURCES_LIST = "resources/list";
    public static final String METHOD_RESOURCES_TEMPLATES_LIST = "resources/templates/list";
    public static final String METHOD_RESOURCES_READ = "resources/read";
    public static final String METHOD_RESOURCES_SUBSCRIBE = "resources/subscribe";
    public static final String METHOD_RESOURCES_UNSUBSCRIBE = "resources/unsubscribe";
    public static final String METHOD_PROMPTS_LIST = "prompts/list";
    public static final String METHOD_PROMPTS_GET = "prompts/get";
    public static final String METHOD_ELICITATION_CREATE = "elicitation/create";
    public static final String METHOD_SAMPLING_CREATE_MESSAGE = "sampling/createMessage";

    public static final String NOTIF_TOOLS_LIST_CHANGED = "notifications/tools/list_changed";
    public static final String NOTIF_RESOURCES_LIST_CHANGED = "notifications/resources/list_changed";
    public static final String NOTIF_RESOURCES_UPDATED = "notifications/resources/updated";
    public static final String NOTIF_PROMPTS_LIST_CHANGED = "notifications/prompts/list_changed";

    public record InitializeResult(
            @NonNull String protocolVersion,
            @NonNull String serverName,
            @NonNull String serverVersion,
            @NonNull McpServerCapabilities capabilities,
            @Nullable String instructions) {
    }

    public record PagedResult<T>(
            @NonNull List<T> items,
            @Nullable String nextCursor) {
        public PagedResult {
            items = List.copyOf(Objects.requireNonNull(items, "items"));
        }
    }

    public record ToolCallResult(
            @NonNull List<ContentPart> content,
            @Nullable String structuredContentJson,
            boolean isError) {
        public ToolCallResult {
            content = List.copyOf(Objects.requireNonNull(content, "content"));
        }
    }

    // -----------------------------------------------------------------------
    // Outbound JSON-RPC 2.0 Requests & Notifications
    // -----------------------------------------------------------------------

    @NonNull
    public String encodeInitialize(
            @NonNull String id,
            @NonNull String clientName,
            @NonNull String clientVersion,
            @NonNull String protocolVersion,
            boolean allowElicitation,
            boolean allowSampling) {
        try {
            JSONObject capabilities = new JSONObject();
            if (allowElicitation) {
                JSONObject elicitation = new JSONObject();
                elicitation.put("form", new JSONObject());
                elicitation.put("url", new JSONObject());
                capabilities.put("elicitation", elicitation);
            }
            if (allowSampling) {
                JSONObject sampling = new JSONObject();
                sampling.put("tools", new JSONObject());
                capabilities.put("sampling", sampling);
            }
            JSONObject clientInfo = new JSONObject()
                    .put("name", Objects.requireNonNull(clientName, "clientName"))
                    .put("version", Objects.requireNonNull(clientVersion, "clientVersion"));
            JSONObject params = new JSONObject()
                    .put("protocolVersion", Objects.requireNonNull(protocolVersion, "protocolVersion"))
                    .put("capabilities", capabilities)
                    .put("clientInfo", clientInfo);
            return encodeRequest(id, METHOD_INITIALIZE, params);
        } catch (JSONException ex) {
            throw new IllegalStateException("Failed to encode initialize request", ex);
        }
    }

    @NonNull
    public String encodeInitializedNotification() {
        return encodeNotification(METHOD_NOTIFICATIONS_INITIALIZED, null);
    }

    @NonNull
    public String encodeCancelledNotification(@NonNull String requestId, @NonNull String reason) {
        try {
            JSONObject params = new JSONObject()
                    .put("requestId", Objects.requireNonNull(requestId, "requestId"))
                    .put("reason", Objects.requireNonNull(reason, "reason"));
            return encodeNotification(METHOD_NOTIFICATIONS_CANCELLED, params);
        } catch (JSONException ex) {
            throw new IllegalStateException("Failed to encode cancelled notification", ex);
        }
    }

    @NonNull
    public String encodePing(@NonNull String id) {
        return encodeRequest(id, METHOD_PING, null);
    }

    @NonNull
    public String encodeToolsList(@NonNull String id, @Nullable String cursor) {
        return encodePagedRequest(id, METHOD_TOOLS_LIST, cursor);
    }

    @NonNull
    public String encodeToolsCall(
            @NonNull String id,
            @NonNull String toolName,
            @NonNull String argumentsJson) {
        try {
            JSONObject args = (argumentsJson == null || argumentsJson.isBlank())
                    ? new JSONObject()
                    : new JSONObject(argumentsJson);
            JSONObject params = new JSONObject()
                    .put("name", Objects.requireNonNull(toolName, "toolName"))
                    .put("arguments", args);
            return encodeRequest(id, METHOD_TOOLS_CALL, params);
        } catch (JSONException ex) {
            throw new JsonRpc20Exception(
                    JsonRpc20Exception.INVALID_PARAMS,
                    "Invalid argumentsJson for tools/call: " + ex.getMessage());
        }
    }

    @NonNull
    public String encodeResourcesList(@NonNull String id, @Nullable String cursor) {
        return encodePagedRequest(id, METHOD_RESOURCES_LIST, cursor);
    }

    @NonNull
    public String encodeResourceTemplatesList(@NonNull String id, @Nullable String cursor) {
        return encodePagedRequest(id, METHOD_RESOURCES_TEMPLATES_LIST, cursor);
    }

    @NonNull
    public String encodeResourcesRead(@NonNull String id, @NonNull String uri) {
        try {
            JSONObject params = new JSONObject().put("uri", Objects.requireNonNull(uri, "uri"));
            return encodeRequest(id, METHOD_RESOURCES_READ, params);
        } catch (JSONException ex) {
            throw new IllegalStateException("Failed to encode resources/read", ex);
        }
    }

    @NonNull
    public String encodeResourcesSubscribe(@NonNull String id, @NonNull String uri) {
        try {
            JSONObject params = new JSONObject().put("uri", Objects.requireNonNull(uri, "uri"));
            return encodeRequest(id, METHOD_RESOURCES_SUBSCRIBE, params);
        } catch (JSONException ex) {
            throw new IllegalStateException("Failed to encode resources/subscribe", ex);
        }
    }

    @NonNull
    public String encodeResourcesUnsubscribe(@NonNull String id, @NonNull String uri) {
        try {
            JSONObject params = new JSONObject().put("uri", Objects.requireNonNull(uri, "uri"));
            return encodeRequest(id, METHOD_RESOURCES_UNSUBSCRIBE, params);
        } catch (JSONException ex) {
            throw new IllegalStateException("Failed to encode resources/unsubscribe", ex);
        }
    }

    @NonNull
    public String encodePromptsList(@NonNull String id, @Nullable String cursor) {
        return encodePagedRequest(id, METHOD_PROMPTS_LIST, cursor);
    }

    @NonNull
    public String encodePromptsGet(
            @NonNull String id,
            @NonNull String name,
            @NonNull Map<String, String> arguments) {
        try {
            JSONObject params = new JSONObject().put("name", Objects.requireNonNull(name, "name"));
            if (!arguments.isEmpty()) {
                JSONObject argsObj = new JSONObject();
                for (Map.Entry<String, String> entry : arguments.entrySet()) {
                    argsObj.put(entry.getKey(), entry.getValue());
                }
                params.put("arguments", argsObj);
            }
            return encodeRequest(id, METHOD_PROMPTS_GET, params);
        } catch (JSONException ex) {
            throw new IllegalStateException("Failed to encode prompts/get", ex);
        }
    }

    @NonNull
    public String encodeJsonRpcResult(@NonNull Object rawId, @NonNull JSONObject result) {
        try {
            return new JSONObject()
                    .put("jsonrpc", JSONRPC_VERSION)
                    .put("id", rawId)
                    .put("result", result)
                    .toString();
        } catch (JSONException ex) {
            throw new IllegalStateException("Failed to encode JSON-RPC result", ex);
        }
    }

    @NonNull
    public String encodeJsonRpcError(
            @Nullable Object rawId,
            int code,
            @NonNull String message,
            @Nullable String dataJson) {
        try {
            JSONObject error = new JSONObject()
                    .put("code", code)
                    .put("message", Objects.requireNonNull(message, "message"));
            if (dataJson != null && !dataJson.isBlank()) {
                error.put("data", dataJson);
            }
            JSONObject envelope = new JSONObject()
                    .put("jsonrpc", JSONRPC_VERSION)
                    .put("id", rawId == null ? JSONObject.NULL : rawId)
                    .put("error", error);
            return envelope.toString();
        } catch (JSONException ex) {
            throw new IllegalStateException("Failed to encode JSON-RPC error", ex);
        }
    }

    // -----------------------------------------------------------------------
    // Inbound Result Decoders
    // -----------------------------------------------------------------------

    @NonNull
    public InitializeResult decodeInitializeResult(@NonNull JSONObject result) {
        String protocolVersion = optNullableString(result, "protocolVersion");
        if (protocolVersion == null || protocolVersion.isBlank()) {
            throw new JsonRpc20Exception(
                    JsonRpc20Exception.INVALID_PARAMS,
                    "Missing protocolVersion in initialize result");
        }
        JSONObject serverInfo = result.optJSONObject("serverInfo");
        String serverName = serverInfo != null ? optStringOrDefault(serverInfo, "name", "unknown") : "unknown";
        String serverVersion = serverInfo != null ? optStringOrDefault(serverInfo, "version", "0.0.0") : "0.0.0";
        String instructions = optNullableString(result, "instructions");

        JSONObject caps = result.optJSONObject("capabilities");
        McpServerCapabilities capabilities = decodeServerCapabilities(caps);
        return new InitializeResult(protocolVersion, serverName, serverVersion, capabilities, instructions);
    }

    @NonNull
    public McpServerCapabilities decodeServerCapabilities(@Nullable JSONObject caps) {
        if (caps == null) {
            return McpServerCapabilities.EMPTY;
        }
        JSONObject tools = caps.optJSONObject("tools");
        JSONObject resources = caps.optJSONObject("resources");
        JSONObject prompts = caps.optJSONObject("prompts");
        JSONObject logging = caps.optJSONObject("logging");
        JSONObject tasks = caps.optJSONObject("tasks");
        return new McpServerCapabilities(
                tools != null,
                tools != null && tools.optBoolean("listChanged", false),
                resources != null,
                resources != null && resources.optBoolean("subscribe", false),
                resources != null && resources.optBoolean("listChanged", false),
                prompts != null,
                prompts != null && prompts.optBoolean("listChanged", false),
                logging != null,
                tasks != null);
    }

    @NonNull
    public PagedResult<McpToolDefinition> decodeToolsListResult(@NonNull JSONObject result) {
        JSONArray arr = result.optJSONArray("tools");
        List<McpToolDefinition> list = new ArrayList<>();
        if (arr != null) {
            for (int i = 0; i < arr.length(); i++) {
                JSONObject item = arr.optJSONObject(i);
                if (item == null) {
                    continue;
                }
                McpToolDefinition def = decodeToolDefinition(item);
                if (def != null) {
                    list.add(def);
                }
            }
        }
        String nextCursor = optNullableString(result, "nextCursor");
        return new PagedResult<>(list, nextCursor);
    }

    @NonNull
    public ToolCallResult decodeToolsCallResult(@NonNull JSONObject result) {
        JSONArray contentArr = result.optJSONArray("content");
        List<ContentPart> parts = new ArrayList<>();
        if (contentArr != null) {
            for (int i = 0; i < contentArr.length(); i++) {
                JSONObject item = contentArr.optJSONObject(i);
                if (item != null) {
                    ContentPart part = decodeContentBlock(item);
                    if (part != null) {
                        parts.add(part);
                    }
                }
            }
        }
        JSONObject structured = result.optJSONObject("structuredContent");
        String structuredJson = structured != null ? structured.toString() : null;
        boolean isError = result.optBoolean("isError", false);
        return new ToolCallResult(parts, structuredJson, isError);
    }

    @NonNull
    public PagedResult<McpResourceDefinition> decodeResourcesListResult(@NonNull JSONObject result) {
        JSONArray arr = result.optJSONArray("resources");
        List<McpResourceDefinition> list = new ArrayList<>();
        if (arr != null) {
            for (int i = 0; i < arr.length(); i++) {
                JSONObject item = arr.optJSONObject(i);
                if (item == null) {
                    continue;
                }
                String uri = optNullableString(item, "uri");
                if (uri == null || uri.isBlank()) {
                    continue;
                }
                String name = optStringOrDefault(item, "name", uri);
                String description = optStringOrDefault(item, "description", "");
                String mimeType = optStringOrDefault(item, "mimeType", "application/octet-stream");
                Long size = item.has("size") && !item.isNull("size") ? item.optLong("size") : null;
                list.add(new McpResourceDefinition(uri, name, description, mimeType, size));
            }
        }
        return new PagedResult<>(list, optNullableString(result, "nextCursor"));
    }

    @NonNull
    public PagedResult<McpResourceTemplate> decodeResourceTemplatesListResult(@NonNull JSONObject result) {
        JSONArray arr = result.optJSONArray("resourceTemplates");
        List<McpResourceTemplate> list = new ArrayList<>();
        if (arr != null) {
            for (int i = 0; i < arr.length(); i++) {
                JSONObject item = arr.optJSONObject(i);
                if (item == null) {
                    continue;
                }
                String uriTemplate = optNullableString(item, "uriTemplate");
                if (uriTemplate == null || uriTemplate.isBlank()) {
                    continue;
                }
                String name = optStringOrDefault(item, "name", uriTemplate);
                String description = optStringOrDefault(item, "description", "");
                String mimeType = optStringOrDefault(item, "mimeType", "application/octet-stream");
                list.add(new McpResourceTemplate(uriTemplate, name, description, mimeType));
            }
        }
        return new PagedResult<>(list, optNullableString(result, "nextCursor"));
    }

    @NonNull
    public List<ContentPart> decodeResourcesReadResult(@NonNull JSONObject result) {
        JSONArray contents = result.optJSONArray("contents");
        List<ContentPart> parts = new ArrayList<>();
        if (contents != null) {
            for (int i = 0; i < contents.length(); i++) {
                JSONObject item = contents.optJSONObject(i);
                if (item == null) {
                    continue;
                }
                String uri = optStringOrDefault(item, "uri", "");
                String mimeType = optStringOrDefault(item, "mimeType", "text/plain");
                String text = optNullableString(item, "text");
                String blob = optNullableString(item, "blob");
                if (text != null) {
                    parts.add(new ContentPart.Text(text));
                } else if (blob != null) {
                    byte[] decoded = decodeBase64Quietly(blob);
                    if (mimeType.toLowerCase(Locale.ROOT).startsWith("image/") && decoded != null) {
                        parts.add(new ContentPart.Image(decoded, mimeType, 0L));
                    } else {
                        parts.add(new ContentPart.DataRef(uri, mimeType, "blob:" + blob.length()));
                    }
                } else if (!uri.isEmpty()) {
                    parts.add(new ContentPart.DataRef(uri, mimeType, null));
                }
            }
        }
        return List.copyOf(parts);
    }

    @NonNull
    public PagedResult<McpPromptDefinition> decodePromptsListResult(@NonNull JSONObject result) {
        JSONArray arr = result.optJSONArray("prompts");
        List<McpPromptDefinition> list = new ArrayList<>();
        if (arr != null) {
            for (int i = 0; i < arr.length(); i++) {
                JSONObject item = arr.optJSONObject(i);
                if (item == null) {
                    continue;
                }
                String name = optNullableString(item, "name");
                if (name == null || name.isBlank()) {
                    continue;
                }
                String description = optStringOrDefault(item, "description", "");
                List<McpPromptDefinition.PromptArgument> args = new ArrayList<>();
                JSONArray argsArr = item.optJSONArray("arguments");
                if (argsArr != null) {
                    for (int j = 0; j < argsArr.length(); j++) {
                        JSONObject argObj = argsArr.optJSONObject(j);
                        if (argObj == null) {
                            continue;
                        }
                        String argName = optNullableString(argObj, "name");
                        if (argName != null && !argName.isBlank()) {
                            args.add(new McpPromptDefinition.PromptArgument(
                                    argName,
                                    optStringOrDefault(argObj, "description", ""),
                                    argObj.optBoolean("required", false)));
                        }
                    }
                }
                list.add(new McpPromptDefinition(name, description, args));
            }
        }
        return new PagedResult<>(list, optNullableString(result, "nextCursor"));
    }

    @NonNull
    public List<McpPromptMessage> decodePromptsGetResult(@NonNull JSONObject result) {
        JSONArray messages = result.optJSONArray("messages");
        List<McpPromptMessage> list = new ArrayList<>();
        if (messages != null) {
            for (int i = 0; i < messages.length(); i++) {
                JSONObject msgObj = messages.optJSONObject(i);
                if (msgObj == null) {
                    continue;
                }
                String role = optStringOrDefault(msgObj, "role", "user");
                List<ContentPart> parts = decodeContentField(msgObj.opt("content"));
                list.add(new McpPromptMessage(role, parts));
            }
        }
        return List.copyOf(list);
    }

    // -----------------------------------------------------------------------
    // Bidirectional Reverse Requests: Elicitation & Sampling (MCP 2025-11-25)
    // -----------------------------------------------------------------------

    @NonNull
    public McpElicitationRequest decodeElicitationRequest(
            @NonNull String requestId,
            @NonNull String serverId,
            @NonNull JSONObject params) {
        String message = optStringOrDefault(params, "message", "");
        String rawMode = optNullableString(params, "mode");
        String url = optNullableString(params, "url");
        JSONObject requestedSchema = params.optJSONObject("requestedSchema");

        McpElicitationRequest.Mode mode;
        if ("url".equalsIgnoreCase(rawMode) || (rawMode == null && url != null && requestedSchema == null)) {
            mode = McpElicitationRequest.Mode.URL;
        } else if (rawMode == null || "form".equalsIgnoreCase(rawMode)) {
            mode = McpElicitationRequest.Mode.FORM;
        } else {
            throw new JsonRpc20Exception(
                    JsonRpc20Exception.INVALID_PARAMS,
                    "Unsupported elicitation mode: " + rawMode);
        }

        if (mode == McpElicitationRequest.Mode.URL) {
            if (url == null || url.isBlank()) {
                throw new JsonRpc20Exception(
                        JsonRpc20Exception.INVALID_PARAMS,
                        "URL elicitation missing required url field");
            }
            String elicitationId = optNullableString(params, "elicitationId");
            return McpElicitationRequest.url(requestId, serverId, message, url, elicitationId);
        }
        if (requestedSchema == null) {
            throw new JsonRpc20Exception(
                    JsonRpc20Exception.INVALID_PARAMS,
                    "FORM elicitation missing required requestedSchema object");
        }
        return McpElicitationRequest.form(requestId, serverId, message, requestedSchema.toString());
    }

    @NonNull
    public JSONObject encodeElicitationResponse(@NonNull McpElicitationResponse response) {
        try {
            JSONObject obj = new JSONObject();
            obj.put("action", response.action().name().toLowerCase(Locale.ROOT));
            if (response.action() == McpElicitationResponse.Action.ACCEPT
                    && response.contentJson() != null
                    && !response.contentJson().isBlank()) {
                obj.put("content", new JSONObject(response.contentJson()));
            }
            return obj;
        } catch (JSONException ex) {
            throw new IllegalArgumentException("Invalid elicitation contentJson", ex);
        }
    }

    @NonNull
    public McpSamplingRequest decodeSamplingRequest(
            @NonNull String serverId,
            @NonNull JSONObject params) {
        JSONArray messagesArr = params.optJSONArray("messages");
        if (messagesArr == null) {
            throw new JsonRpc20Exception(
                    JsonRpc20Exception.INVALID_PARAMS,
                    "sampling/createMessage requires messages array");
        }
        List<McpSamplingRequest.SamplingMessage> messages = new ArrayList<>();
        for (int i = 0; i < messagesArr.length(); i++) {
            JSONObject msgObj = messagesArr.optJSONObject(i);
            if (msgObj == null) {
                continue;
            }
            String role = optStringOrDefault(msgObj, "role", "user");
            List<ContentPart> content = decodeContentField(msgObj.opt("content"));
            messages.add(new McpSamplingRequest.SamplingMessage(role, content));
        }

        int maxTokens = params.optInt("maxTokens", -1);
        if (maxTokens <= 0) {
            throw new JsonRpc20Exception(
                    JsonRpc20Exception.INVALID_PARAMS,
                    "sampling/createMessage requires positive maxTokens");
        }

        String systemPrompt = optNullableString(params, "systemPrompt");
        Double temperature = params.has("temperature") && !params.isNull("temperature")
                ? params.optDouble("temperature")
                : null;

        List<McpToolDefinition> tools = new ArrayList<>();
        JSONArray toolsArr = params.optJSONArray("tools");
        if (toolsArr != null) {
            for (int i = 0; i < toolsArr.length(); i++) {
                JSONObject toolObj = toolsArr.optJSONObject(i);
                if (toolObj != null) {
                    McpToolDefinition def = decodeToolDefinition(toolObj);
                    if (def != null) {
                        tools.add(def);
                    }
                }
            }
        }

        String toolChoice = null;
        if (params.has("toolChoice") && !params.isNull("toolChoice")) {
            Object tc = params.opt("toolChoice");
            if (tc instanceof String s) {
                toolChoice = s;
            } else if (tc instanceof JSONObject tcObj) {
                toolChoice = optNullableString(tcObj, "mode");
                if (toolChoice == null) {
                    toolChoice = tcObj.toString();
                }
            }
        }

        List<String> stopSequences = new ArrayList<>();
        JSONArray stopArr = params.optJSONArray("stopSequences");
        if (stopArr != null) {
            for (int i = 0; i < stopArr.length(); i++) {
                String s = stopArr.optString(i, null);
                if (s != null) {
                    stopSequences.add(s);
                }
            }
        }

        return new McpSamplingRequest(
                serverId,
                messages,
                systemPrompt,
                tools,
                toolChoice,
                maxTokens,
                temperature,
                stopSequences);
    }

    @NonNull
    public JSONObject encodeSamplingResponse(@NonNull McpSamplingResponse response) {
        try {
            JSONObject obj = new JSONObject();
            obj.put("role", response.role());
            obj.put("model", response.model());
            if (response.stopReason() != null) {
                obj.put("stopReason", response.stopReason());
            }
            if (response.content().size() == 1) {
                obj.put("content", encodeContentPart(response.content().get(0)));
            } else {
                JSONArray arr = new JSONArray();
                for (ContentPart part : response.content()) {
                    arr.put(encodeContentPart(part));
                }
                obj.put("content", arr);
            }
            return obj;
        } catch (JSONException ex) {
            throw new IllegalStateException("Failed to encode sampling response", ex);
        }
    }

    // -----------------------------------------------------------------------
    // Internal Helpers
    // -----------------------------------------------------------------------

    @NonNull
    private String encodeRequest(@NonNull String id, @NonNull String method, @Nullable JSONObject params) {
        try {
            JSONObject obj = new JSONObject()
                    .put("jsonrpc", JSONRPC_VERSION)
                    .put("id", id)
                    .put("method", method);
            if (params != null) {
                obj.put("params", params);
            }
            return obj.toString();
        } catch (JSONException ex) {
            throw new IllegalStateException("Failed to encode request " + method, ex);
        }
    }

    @NonNull
    private String encodeNotification(@NonNull String method, @Nullable JSONObject params) {
        try {
            JSONObject obj = new JSONObject()
                    .put("jsonrpc", JSONRPC_VERSION)
                    .put("method", method);
            if (params != null) {
                obj.put("params", params);
            }
            return obj.toString();
        } catch (JSONException ex) {
            throw new IllegalStateException("Failed to encode notification " + method, ex);
        }
    }

    @NonNull
    private String encodePagedRequest(@NonNull String id, @NonNull String method, @Nullable String cursor) {
        if (cursor == null || cursor.isBlank()) {
            return encodeRequest(id, method, null);
        }
        try {
            JSONObject params = new JSONObject().put("cursor", cursor);
            return encodeRequest(id, method, params);
        } catch (JSONException ex) {
            throw new IllegalStateException("Failed to encode paged request " + method, ex);
        }
    }

    @Nullable
    private McpToolDefinition decodeToolDefinition(@NonNull JSONObject item) {
        String name = optNullableString(item, "name");
        if (name == null || name.isBlank()) {
            return null;
        }
        String description = optStringOrDefault(item, "description", "");
        String title = optNullableString(item, "title");
        JSONObject schemaObj = item.optJSONObject("inputSchema");
        String inputSchemaJson = schemaObj != null ? schemaObj.toString() : ToolSpec.EMPTY_OBJECT_SCHEMA;
        JSONObject outputSchemaObj = item.optJSONObject("outputSchema");
        String outputSchemaJson = outputSchemaObj != null ? outputSchemaObj.toString() : null;
        ToolAnnotations annotations = decodeToolAnnotations(item.optJSONObject("annotations"));
        return new McpToolDefinition(name, description, inputSchemaJson, annotations, title, outputSchemaJson);
    }

    @NonNull
    private ToolAnnotations decodeToolAnnotations(@Nullable JSONObject obj) {
        if (obj == null) {
            // MCP 2025 规范零信任默认值：readOnly=false, destructive=true, idempotent=false, openWorld=true
            return ToolAnnotations.ACTION_OPEN_WORLD;
        }
        boolean readOnly = obj.optBoolean("readOnlyHint", false);
        boolean destructive = obj.optBoolean("destructiveHint", !readOnly);
        boolean idempotent = obj.optBoolean("idempotentHint", false);
        boolean openWorld = obj.optBoolean("openWorldHint", true);
        return new ToolAnnotations(readOnly, destructive, idempotent, openWorld);
    }

    @NonNull
    private List<ContentPart> decodeContentField(@Nullable Object rawContent) {
        List<ContentPart> parts = new ArrayList<>();
        if (rawContent instanceof JSONObject obj) {
            ContentPart part = decodeContentBlock(obj);
            if (part != null) {
                parts.add(part);
            }
        } else if (rawContent instanceof JSONArray arr) {
            for (int i = 0; i < arr.length(); i++) {
                JSONObject obj = arr.optJSONObject(i);
                if (obj != null) {
                    ContentPart part = decodeContentBlock(obj);
                    if (part != null) {
                        parts.add(part);
                    }
                }
            }
        }
        return parts;
    }

    @Nullable
    private ContentPart decodeContentBlock(@NonNull JSONObject block) {
        String type = optStringOrDefault(block, "type", "text");
        return switch (type) {
            case "text" -> new ContentPart.Text(optStringOrDefault(block, "text", ""));
            case "image" -> {
                String data = optNullableString(block, "data");
                String mime = optStringOrDefault(block, "mimeType", "image/png");
                byte[] decoded = data != null ? decodeBase64Quietly(data) : null;
                yield decoded != null
                        ? new ContentPart.Image(decoded, mime, 0L)
                        : new ContentPart.Text("[invalid image payload]");
            }
            case "resource" -> {
                JSONObject res = block.optJSONObject("resource");
                if (res == null) {
                    yield null;
                }
                String text = optNullableString(res, "text");
                if (text != null) {
                    yield new ContentPart.Text(text);
                }
                String uri = optStringOrDefault(res, "uri", "");
                String mime = optStringOrDefault(res, "mimeType", "application/octet-stream");
                yield new ContentPart.DataRef(uri, mime, null);
            }
            case "resource_link" -> {
                String uri = optStringOrDefault(block, "uri", "");
                String mime = optStringOrDefault(block, "mimeType", "application/octet-stream");
                String name = optNullableString(block, "name");
                yield new ContentPart.DataRef(uri, mime, name);
            }
            case "tool_use" -> {
                String id = optStringOrDefault(block, "id", "");
                String name = optStringOrDefault(block, "name", "");
                JSONObject input = block.optJSONObject("input");
                yield new ContentPart.ToolInvocation(id, name, input != null ? input.toString() : "{}");
            }
            case "tool_result" -> {
                String id = optStringOrDefault(block, "toolUseId", "");
                String name = optStringOrDefault(block, "name", "");
                boolean isError = block.optBoolean("isError", false);
                yield new ContentPart.ToolOutput(id, name, block.toString(), isError);
            }
            default -> new ContentPart.Text(block.toString());
        };
    }

    @NonNull
    private JSONObject encodeContentPart(@NonNull ContentPart part) throws JSONException {
        if (part instanceof ContentPart.Text text) {
            return new JSONObject().put("type", "text").put("text", text.text());
        }
        if (part instanceof ContentPart.Image image) {
            return new JSONObject()
                    .put("type", "image")
                    .put("mimeType", image.mimeType())
                    .put("data", Base64.getEncoder().encodeToString(image.data()));
        }
        if (part instanceof ContentPart.ToolInvocation inv) {
            return new JSONObject()
                    .put("type", "tool_use")
                    .put("id", inv.callId())
                    .put("name", inv.toolName())
                    .put("input", new JSONObject(inv.argumentsJson()));
        }
        if (part instanceof ContentPart.DataRef ref) {
            JSONObject obj = new JSONObject()
                    .put("type", "resource_link")
                    .put("uri", ref.uri())
                    .put("mimeType", ref.mimeType());
            if (ref.label() != null) {
                obj.put("name", ref.label());
            }
            return obj;
        }
        return new JSONObject().put("type", "text").put("text", part.toString());
    }

    @Nullable
    static String optNullableString(@NonNull JSONObject obj, @NonNull String key) {
        if (!obj.has(key) || obj.isNull(key)) {
            return null;
        }
        Object raw = obj.opt(key);
        return raw instanceof String s ? s : null;
    }

    @NonNull
    static String optStringOrDefault(
            @NonNull JSONObject obj,
            @NonNull String key,
            @NonNull String fallback) {
        String value = optNullableString(obj, key);
        return value != null ? value : fallback;
    }

    @Nullable
    private static byte[] decodeBase64Quietly(@NonNull String base64) {
        try {
            return Base64.getDecoder().decode(base64);
        } catch (IllegalArgumentException ex) {
            return null;
        }
    }
}
