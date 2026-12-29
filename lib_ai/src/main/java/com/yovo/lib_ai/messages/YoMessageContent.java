package com.yovo.lib_ai.messages;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import org.json.JSONException;
import org.json.JSONObject;

import java.util.List;

/**
 * Messages 的一条内容块。图片源的媒体类型和载荷分开存放。
 * 解码出来的服务端工具块保留原始 JSON，便于无损回放。
 */
public final class YoMessageContent {

    public enum Type {
        TEXT,
        IMAGE,
        DOCUMENT,
        TOOL_USE,
        TOOL_RESULT,
        THINKING,
        REDACTED_THINKING,
        SERVER_TOOL_USE,
        WEB_SEARCH_TOOL_RESULT,
        WEB_FETCH_TOOL_RESULT,
        CODE_EXECUTION_TOOL_RESULT,
        MCP_TOOL_RESULT
    }

    private final Type type;
    @Nullable
    private final String text;
    @Nullable
    private final String id;
    @Nullable
    private final String name;
    @Nullable
    private final JSONObject input;
    @Nullable
    private final String signature;
    @Nullable
    private final String sourceType;
    @Nullable
    private final String mediaType;
    @Nullable
    private final String payload;
    @Nullable
    private final JSONObject cacheControl;
    @Nullable
    private final String rawJson;
    @Nullable
    private final List<YoMessageContent> contentBlocks;
    private final boolean isError;

    private YoMessageContent(
            Type type,
            @Nullable String text,
            @Nullable String id,
            @Nullable String name,
            @Nullable JSONObject input,
            @Nullable String signature,
            @Nullable String sourceType,
            @Nullable String mediaType,
            @Nullable String payload,
            @Nullable JSONObject cacheControl,
            @Nullable String rawJson) {
        this(type, text, id, name, input, signature, sourceType, mediaType, payload, cacheControl, rawJson, null, false);
    }

    private YoMessageContent(
            Type type,
            @Nullable String text,
            @Nullable String id,
            @Nullable String name,
            @Nullable JSONObject input,
            @Nullable String signature,
            @Nullable String sourceType,
            @Nullable String mediaType,
            @Nullable String payload,
            @Nullable JSONObject cacheControl,
            @Nullable String rawJson,
            @Nullable List<YoMessageContent> contentBlocks) {
        this(type, text, id, name, input, signature, sourceType, mediaType, payload, cacheControl, rawJson, contentBlocks, false);
    }

    private YoMessageContent(
            Type type,
            @Nullable String text,
            @Nullable String id,
            @Nullable String name,
            @Nullable JSONObject input,
            @Nullable String signature,
            @Nullable String sourceType,
            @Nullable String mediaType,
            @Nullable String payload,
            @Nullable JSONObject cacheControl,
            @Nullable String rawJson,
            @Nullable List<YoMessageContent> contentBlocks,
            boolean isError) {
        this.type = type;
        this.text = text;
        this.id = id;
        this.name = name;
        this.input = input;
        this.signature = signature;
        this.sourceType = sourceType;
        this.mediaType = mediaType;
        this.payload = payload;
        this.cacheControl = cacheControl;
        this.rawJson = rawJson;
        this.contentBlocks = contentBlocks == null || contentBlocks.isEmpty() ? null : List.copyOf(contentBlocks);
        this.isError = isError;
    }

    @NonNull
    public static YoMessageContent text(@NonNull String text) {
        return new YoMessageContent(Type.TEXT, text, null, null, null, null, null, null, null, null, null);
    }

    @NonNull
    public static YoMessageContent imageUrl(@NonNull String url) {
        return source(Type.IMAGE, "url", null, httpUrl(url));
    }

    @NonNull
    public static YoMessageContent imageBase64(@NonNull String mediaType, @NonNull String data) {
        return source(Type.IMAGE, "base64", imageMediaType(mediaType), base64Payload(data));
    }

    @NonNull
    public static YoMessageContent imageFile(@NonNull String fileId) {
        return source(Type.IMAGE, "file", null, required(fileId, "fileId"));
    }

    @NonNull
    public static YoMessageContent documentUrl(@NonNull String url) {
        return source(Type.DOCUMENT, "url", null, httpUrl(url));
    }

    @NonNull
    public static YoMessageContent documentBase64(@NonNull String mediaType, @NonNull String data) {
        return source(Type.DOCUMENT, "base64", documentMediaType(mediaType), base64Payload(data));
    }

    @NonNull
    public static YoMessageContent documentFile(@NonNull String fileId) {
        return source(Type.DOCUMENT, "file", null, required(fileId, "fileId"));
    }

    @NonNull
    public static YoMessageContent documentText(@NonNull String text) {
        return source(Type.DOCUMENT, "text", "text/plain", required(text, "text"));
    }

    @NonNull
    public static YoMessageContent toolUse(@NonNull String id, @NonNull String name, @NonNull JSONObject input) {
        if (id.isBlank() || name.isBlank()) {
            throw new IllegalArgumentException("tool use id and name are required");
        }
        return new YoMessageContent(Type.TOOL_USE, null, id, name, copy(input), null, null, null, null, null, null);
    }

    @NonNull
    public static YoMessageContent toolResult(@NonNull String toolUseId, @NonNull String content) {
        return toolResult(toolUseId, content, false);
    }

    @NonNull
    public static YoMessageContent toolResult(
            @NonNull String toolUseId,
            @NonNull String content,
            boolean isError) {
        if (toolUseId.isBlank()) {
            throw new IllegalArgumentException("toolUseId is required");
        }
        return new YoMessageContent(
                Type.TOOL_RESULT, content, toolUseId, null, null, null, null, null, null, null, null, null, isError);
    }

    /** 多模态工具结果块（如文本 JSON + Base64 图片块）。 */
    @NonNull
    public static YoMessageContent toolResult(@NonNull String toolUseId, @NonNull List<YoMessageContent> blocks) {
        return toolResult(toolUseId, blocks, false);
    }

    /** 多模态工具结果块（如文本 JSON + Base64 图片块），可选标记 {@code is_error}。 */
    @NonNull
    public static YoMessageContent toolResult(
            @NonNull String toolUseId,
            @NonNull List<YoMessageContent> blocks,
            boolean isError) {
        if (toolUseId.isBlank()) {
            throw new IllegalArgumentException("toolUseId is required");
        }
        if (blocks.isEmpty()) {
            throw new IllegalArgumentException("toolResult blocks must not be empty");
        }
        return new YoMessageContent(
                Type.TOOL_RESULT, null, toolUseId, null, null, null, null, null, null, null, null, blocks, isError);
    }

    @NonNull
    public static YoMessageContent thinking(@NonNull String thinking) {
        return thinking(thinking, null);
    }

    @NonNull
    public static YoMessageContent thinking(@NonNull String thinking, @Nullable String signature) {
        return new YoMessageContent(Type.THINKING, thinking, null, null, null, signature, null, null, null, null, null);
    }

    @NonNull
    public static YoMessageContent redactedThinking(@NonNull String data) {
        return new YoMessageContent(
                Type.REDACTED_THINKING, null, null, null, null, null, null, null, required(data, "data"), null, null);
    }

    /**
     * 服务端工具调用块（{@code server_tool_use}），保留原始 JSON。
     */
    @NonNull
    public static YoMessageContent serverToolUse(
            @NonNull String id,
            @NonNull String name,
            @NonNull JSONObject input,
            @NonNull String rawJson) {
        if (id.isBlank() || name.isBlank()) {
            throw new IllegalArgumentException("server tool use id and name are required");
        }
        return new YoMessageContent(
                Type.SERVER_TOOL_USE, null, id, name, copy(input), null, null, null, null, null, rawJson);
    }

    /**
     * 服务端工具结果块（{@code web_search_tool_result} 等），保留原始 JSON。
     */
    @NonNull
    public static YoMessageContent serverToolResult(
            @NonNull Type type,
            @NonNull String toolUseId,
            @NonNull String rawJson) {
        if (!isServerToolResult(type)) {
            throw new IllegalArgumentException("type must be a server tool result type");
        }
        if (toolUseId.isBlank()) {
            throw new IllegalArgumentException("toolUseId is required");
        }
        return new YoMessageContent(type, null, toolUseId, null, null, null, null, null, null, null, rawJson);
    }

    @NonNull
    public static YoMessageContent webSearchToolResult(@NonNull String toolUseId, @NonNull String rawJson) {
        return serverToolResult(Type.WEB_SEARCH_TOOL_RESULT, toolUseId, rawJson);
    }

    public static boolean isServerToolResult(@NonNull Type type) {
        return type == Type.WEB_SEARCH_TOOL_RESULT
                || type == Type.WEB_FETCH_TOOL_RESULT
                || type == Type.CODE_EXECUTION_TOOL_RESULT
                || type == Type.MCP_TOOL_RESULT;
    }

    /**
     * 返回带块级 prompt-cache 标记的副本。
     */
    @NonNull
    public YoMessageContent withCache(@Nullable JSONObject cacheControl) {
        return new YoMessageContent(
                type,
                text,
                id,
                name,
                input == null ? null : copy(input),
                signature,
                sourceType,
                mediaType,
                payload,
                cacheControl == null ? null : copy(cacheControl),
                rawJson,
                contentBlocks,
                isError);
    }

    @NonNull
    public Type type() {
        return type;
    }

    @Nullable
    public String text() {
        return text;
    }

    @Nullable
    public String id() {
        return id;
    }

    @Nullable
    public String name() {
        return name;
    }

    @Nullable
    public String signature() {
        return signature;
    }

    @Nullable
    public String sourceType() {
        return sourceType;
    }

    @Nullable
    public String mediaType() {
        return mediaType;
    }

    @Nullable
    public String payload() {
        return payload;
    }

    @Nullable
    public JSONObject cacheControl() {
        return cacheControl == null ? null : copy(cacheControl);
    }

    @Nullable
    public String rawJson() {
        return rawJson;
    }

    @Nullable
    public List<YoMessageContent> contentBlocks() {
        return contentBlocks;
    }

    /** 工具结果是否为错误（对应 Anthropic {@code is_error}）。 */
    public boolean isError() {
        return isError;
    }

    @Nullable
    public JSONObject input() {
        return input == null ? null : copy(input);
    }

    private static YoMessageContent source(Type type, String sourceType, @Nullable String mediaType, String payload) {
        return new YoMessageContent(type, null, null, null, null, null, sourceType, mediaType, payload, null, null);
    }

    @NonNull
    private static String httpUrl(@NonNull String url) {
        String value = required(url, "url");
        if (!value.startsWith("https://") && !value.startsWith("http://")) {
            throw new IllegalArgumentException("url must be an http(s) URL");
        }
        return value;
    }

    @NonNull
    private static String imageMediaType(@NonNull String mediaType) {
        String value = required(mediaType, "mediaType").toLowerCase();
        return switch (value) {
            case "image/jpeg", "image/png", "image/gif", "image/webp" -> value;
            default -> throw new IllegalArgumentException("mediaType must be image/jpeg, image/png, image/gif, or image/webp");
        };
    }

    @NonNull
    private static String documentMediaType(@NonNull String mediaType) {
        String value = required(mediaType, "mediaType").toLowerCase();
        if (!value.equals("application/pdf") && !value.equals("text/plain")) {
            throw new IllegalArgumentException("document mediaType must be application/pdf or text/plain");
        }
        return value;
    }

    @NonNull
    private static String base64Payload(@NonNull String data) {
        String value = required(data, "data");
        if (value.startsWith("data:")) {
            throw new IllegalArgumentException("data must be the base64 payload, with mediaType set separately");
        }
        return value;
    }

    @NonNull
    private static String required(@Nullable String value, @NonNull String name) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(name + " is required");
        }
        return value.trim();
    }

    private static JSONObject copy(JSONObject json) {
        try {
            return new JSONObject(json.toString());
        } catch (JSONException exception) {
            throw new IllegalArgumentException("Invalid JSON object", exception);
        }
    }
}
