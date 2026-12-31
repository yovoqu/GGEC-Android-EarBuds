package com.yovo.lib_ai.internal.responses;

import androidx.annotation.Nullable;

import com.yovo.lib_ai.internal.json.Jsons;
import com.yovo.lib_ai.internal.protocol.UsageFields;
import com.yovo.lib_ai.responses.YoResponseContentPart;
import com.yovo.lib_ai.responses.YoResponseInput;
import com.yovo.lib_ai.responses.YoResponseObject;
import com.yovo.lib_ai.responses.YoResponseOutputItem;
import com.yovo.lib_ai.responses.YoResponseRequest;
import com.yovo.lib_ai.responses.YoResponseStreamEvent;
import com.yovo.lib_ai.responses.YoResponseTextFormat;
import com.yovo.lib_ai.responses.YoResponseTool;
import com.yovo.lib_ai.responses.YoResponseToolChoice;
import com.yovo.lib_ai.responses.YoResponseUsage;
import com.yovo.lib_ai.schema.YoJsonSchema;
import com.yovo.lib_ai.schema.YoSchemaDialect;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;

public final class ResponsesCodec {

    private ResponsesCodec() {
    }

    public static JSONObject encodeHttp(YoResponseRequest request, boolean stream) throws JSONException {
        JSONObject json = encode(request, stream);
        json.remove("generate");
        return json;
    }

    public static JSONObject encodeWebSocket(YoResponseRequest request, @Nullable String streamId) throws JSONException {
        JSONObject json = encode(request, false);
        json.put("type", ResponsesEvents.CREATE);
        json.remove("stream");
        json.remove("background");
        if (streamId != null) {
            json.put("stream_id", streamId);
        }
        if (request.generate() != null) {
            json.put("generate", request.generate());
        }
        return json;
    }

    public static JSONObject encodeSteer(String previousResponseId, Object input) throws JSONException {
        JSONObject json = new JSONObject();
        json.put("type", ResponsesEvents.STEER);
        json.put("previous_response_id", previousResponseId);
        json.put("input", input);
        return json;
    }

    public static Object encodeInputValue(YoResponseRequest request) throws JSONException {
        if (request.inputText() != null) {
            return request.inputText();
        }
        return encodeItems(request.inputItems());
    }

    public static JSONArray encodeItems(List<YoResponseInput> items) throws JSONException {
        JSONArray array = new JSONArray();
        for (YoResponseInput item : items) {
            array.put(encodeItem(item));
        }
        return array;
    }

    public static YoResponseObject decodeResponse(String raw) {
        return decodeResponse(Jsons.parseObject(raw));
    }

    public static YoResponseObject decodeResponse(JSONObject json) {
        JSONArray output = Jsons.optArray(json, "output");
        List<YoResponseOutputItem> items = new ArrayList<>();
        if (output != null) {
            for (int i = 0; i < output.length(); i++) {
                JSONObject item = output.optJSONObject(i);
                if (item != null) {
                    items.add(decodeItem(item));
                }
            }
        }
        Boolean background = null;
        if (json.has("background") && !json.isNull("background")) {
            background = json.optBoolean("background", false);
        }
        JSONObject incomplete = Jsons.optObject(json, "incomplete_details");
        String incompleteReason = incomplete == null ? null : Jsons.optString(incomplete, "reason");
        return new YoResponseObject(
                Jsons.optString(json, "id"),
                Jsons.optString(json, "status"),
                Jsons.optString(json, "model"),
                items,
                decodeUsage(Jsons.optObject(json, "usage")),
                json.toString(),
                background,
                incompleteReason);
    }

    public static YoResponseStreamEvent decodeEvent(JSONObject json) {
        return new YoResponseStreamEvent(
                json.optString("type", ""),
                Jsons.optString(json, "stream_id"),
                Jsons.optString(json, "delta"),
                json.optInt("output_index", -1),
                json.toString());
    }

    private static JSONObject encode(YoResponseRequest request, boolean stream) throws JSONException {
        JSONObject json = new JSONObject();
        json.put("model", request.model());
        json.put("input", encodeInputValue(request));
        Jsons.put(json, "instructions", request.instructions());
        Jsons.put(json, "previous_response_id", request.previousResponseId());
        if (!request.tools().isEmpty()) {
            JSONArray tools = new JSONArray();
            for (YoResponseTool tool : request.tools()) {
                tools.put(encodeTool(tool));
            }
            json.put("tools", tools);
        }
        if (request.toolChoice() != null) {
            json.put("tool_choice", encodeToolChoice(request.toolChoice()));
        }
        Jsons.put(json, "parallel_tool_calls", request.parallelToolCalls());
        Jsons.put(json, "max_output_tokens", request.maxOutputTokens());
        Jsons.put(json, "temperature", request.temperature());
        Jsons.put(json, "top_p", request.topP());
        Jsons.put(json, "store", request.store());
        if (request.textFormat() != null || request.textVerbosity() != null) {
            json.put("text", encodeText(request.textFormat(), request.textVerbosity()));
        }
        if (request.background() != null) {
            json.put("background", request.background());
        }
        Jsons.put(json, "context_management", request.contextManagement());
        if (request.conversation() != null) {
            json.put("conversation", request.conversation());
        }
        if (!request.include().isEmpty()) {
            JSONArray include = new JSONArray();
            for (String item : request.include()) {
                include.put(item);
            }
            json.put("include", include);
        }
        String promptCacheKey = request.promptCacheKey();
        String promptCacheRetention = request.promptCacheRetention();
        JSONObject cacheOptions = request.promptCacheOptions();
        if (cacheOptions != null) {
            if (promptCacheKey == null || promptCacheKey.isBlank()) {
                String key = cacheOptions.optString("key", "");
                if (!key.isBlank()) {
                    promptCacheKey = key.trim();
                }
            }
            if (promptCacheRetention == null || promptCacheRetention.isBlank()) {
                String retention = cacheOptions.optString("retention", "");
                if (!retention.isBlank()) {
                    promptCacheRetention = retention.trim();
                }
            }
        }
        Jsons.put(json, "prompt_cache_key", promptCacheKey);
        Jsons.put(json, "prompt_cache_retention", promptCacheRetention);
        Jsons.put(json, "reasoning", request.reasoning());
        Jsons.put(json, "truncation", request.truncation());
        Jsons.put(json, "max_tool_calls", request.maxToolCalls());
        Jsons.put(json, "safety_identifier", request.safetyIdentifier());
        Jsons.put(json, "service_tier", request.serviceTier());
        Jsons.put(json, "metadata", request.metadata());
        if (stream) {
            json.put("stream", true);
        } else {
            json.remove("stream");
        }
        return json;
    }

    private static JSONObject encodeItem(YoResponseInput item) throws JSONException {
        JSONObject json = new JSONObject();
        switch (item.type()) {
            case MESSAGE -> {
                json.put("type", "message");
                json.put("role", item.role());
                JSONArray content = new JSONArray();
                if (!item.parts().isEmpty()) {
                    for (YoResponseContentPart part : item.parts()) {
                        content.put(encodeContentPart(part));
                    }
                } else {
                    // 助手历史是模型已经说过的话，协议要求标成 output_text，input_text 会被官方接口拒绝。
                    JSONObject text = new JSONObject();
                    text.put("type", "assistant".equals(item.role()) ? "output_text" : "input_text");
                    text.put("text", item.text());
                    content.put(text);
                }
                json.put("content", content);
            }
            case FUNCTION_CALL -> {
                json.put("type", "function_call");
                json.put("call_id", item.callId());
                json.put("name", item.name());
                json.put("arguments", item.arguments());
            }
            case FUNCTION_CALL_OUTPUT -> {
                json.put("type", "function_call_output");
                json.put("call_id", item.callId());
                json.put("output", item.output());
            }
            default -> throw new JSONException("Unsupported input type");
        }
        return json;
    }

    private static JSONObject encodeContentPart(YoResponseContentPart part) throws JSONException {
        JSONObject json = new JSONObject();
        switch (part.kind()) {
            case INPUT_TEXT -> {
                json.put("type", "input_text");
                json.put("text", part.text());
            }
            case INPUT_IMAGE -> {
                json.put("type", "input_image");
                if (part.fileId() != null) {
                    json.put("file_id", part.fileId());
                } else {
                    json.put("image_url", part.imageUrl());
                    if (part.detail() != null) {
                        json.put("detail", part.detail());
                    }
                }
            }
            case INPUT_FILE -> {
                json.put("type", "input_file");
                if (part.fileId() != null) {
                    json.put("file_id", part.fileId());
                } else if (part.fileData() != null) {
                    json.put("file_data", part.fileData());
                    json.put("filename", part.filename());
                } else {
                    json.put("file_url", part.fileUrl());
                }
                if (part.detail() != null) {
                    json.put("detail", part.detail());
                }
            }
            default -> throw new JSONException("Unsupported content part");
        }
        return json;
    }

    private static JSONObject encodeTool(YoResponseTool tool) throws JSONException {
        JSONObject json = new JSONObject();
        YoResponseTool.ServerTool serverTool = tool.serverTool();
        if (serverTool != null) {
            json.put("type", serverTool.wireType());
            JSONObject options = serverTool.options();
            java.util.Iterator<String> keys = options.keys();
            while (keys.hasNext()) {
                String key = keys.next();
                if ("type".equals(key)) {
                    continue;
                }
                json.put(key, options.get(key));
            }
            return json;
        }
        json.put("type", "function");
        json.put("name", tool.name());
        Jsons.put(json, "description", tool.description());
        boolean strict = Boolean.TRUE.equals(tool.strict());
        json.put("parameters", YoJsonSchema.compileToolParameters(
                tool.parameters(), YoSchemaDialect.OPENAI_FUNCTION, strict));
        Jsons.put(json, "strict", tool.strict());
        return json;
    }

    private static Object encodeToolChoice(YoResponseToolChoice choice) throws JSONException {
        return switch (choice.kind()) {
            case AUTO -> "auto";
            case NONE -> "none";
            case REQUIRED -> "required";
            case FUNCTION -> {
                JSONObject json = new JSONObject();
                json.put("type", "function");
                json.put("name", choice.functionName());
                yield json;
            }
        };
    }

    private static JSONObject encodeText(@Nullable YoResponseTextFormat format, @Nullable String verbosity)
            throws JSONException {
        JSONObject encoded = new JSONObject();
        if (format != null) {
            JSONObject inner = new JSONObject();
            switch (format.kind()) {
                case TEXT -> inner.put("type", "text");
                case JSON_OBJECT -> inner.put("type", "json_object");
                case JSON_SCHEMA -> {
                    inner.put("type", "json_schema");
                    inner.put("name", format.name());
                    inner.put("strict", format.strict());
                    inner.put("schema", YoJsonSchema.compileStructuredOutput(
                            format.schema(), YoSchemaDialect.OPENAI_STRUCTURED_OUTPUT, format.strict()));
                }
                default -> throw new JSONException("Unsupported text format");
            }
            encoded.put("format", inner);
        }
        if (verbosity != null) {
            encoded.put("verbosity", verbosity);
        }
        return encoded;
    }

    private static YoResponseOutputItem decodeItem(JSONObject item) {
        String type = item.optString("type", "");
        String text = null;
        JSONArray content = Jsons.optArray(item, "content");
        if (content != null) {
            StringBuilder builder = new StringBuilder();
            for (int i = 0; i < content.length(); i++) {
                JSONObject part = content.optJSONObject(i);
                if (part == null) {
                    continue;
                }
                String partType = part.optString("type");
                if ("output_text".equals(partType)) {
                    String piece = Jsons.optString(part, "text");
                    if (piece != null) {
                        builder.append(piece);
                    }
                } else if ("refusal".equals(partType)) {
                    String piece = Jsons.optString(part, "refusal");
                    if (piece == null) {
                        piece = Jsons.optString(part, "text");
                    }
                    if (piece != null) {
                        builder.append(piece);
                    }
                }
            }
            text = builder.toString();
        }
        return new YoResponseOutputItem(
                type,
                Jsons.optString(item, "id"),
                Jsons.optString(item, "role"),
                Jsons.optString(item, "status"),
                text,
                Jsons.optString(item, "name"),
                Jsons.optString(item, "call_id"),
                Jsons.optString(item, "arguments"),
                item.toString());
    }

    /**
     * Responses 的用量。协议自带合计就照抄，没有（0）时才自己相加；
     * 缓存命中的令牌在 {@code input_tokens_details} 里，单独取出来。
     */
    @Nullable
    private static YoResponseUsage decodeUsage(@Nullable JSONObject usage) {
        if (usage == null) {
            return null;
        }
        int input = UsageFields.intOrZero(usage, "input_tokens");
        int output = UsageFields.intOrZero(usage, "output_tokens");
        int total = UsageFields.intOrZero(usage, "total_tokens");
        return new YoResponseUsage(input, output, total,
                UsageFields.cachedTokens(usage),
                UsageFields.cacheCreationTokens(usage),
                UsageFields.reasoningTokens(usage),
                UsageFields.cost(usage));
    }
}
