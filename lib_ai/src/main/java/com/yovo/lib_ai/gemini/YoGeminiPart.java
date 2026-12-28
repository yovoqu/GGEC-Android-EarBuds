package com.yovo.lib_ai.gemini;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import org.json.JSONException;
import org.json.JSONObject;

import java.util.Objects;

/**
 * Gemini {@code Content.parts[]} 中的单个多模态/推理/工具片段。
 */
public final class YoGeminiPart {

    private static final String BASE64_ALPHABET =
            "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/";

    public enum Type {
        TEXT,
        INLINE_DATA,
        THOUGHT,
        FUNCTION_CALL,
        FUNCTION_RESPONSE
    }

    private final Type type;
    @Nullable
    private final String text;
    @Nullable
    private final String mimeType;
    @Nullable
    private final String data;
    @Nullable
    private final String thoughtSignature;
    @Nullable
    private final String functionCallId;
    @Nullable
    private final String functionName;
    @Nullable
    private final JSONObject functionArgs;
    @Nullable
    private final JSONObject functionResponse;

    private YoGeminiPart(
            Type type,
            @Nullable String text,
            @Nullable String mimeType,
            @Nullable String data,
            @Nullable String thoughtSignature,
            @Nullable String functionCallId,
            @Nullable String functionName,
            @Nullable JSONObject functionArgs,
            @Nullable JSONObject functionResponse) {
        this.type = type;
        this.text = text;
        this.mimeType = mimeType;
        this.data = data;
        this.thoughtSignature = thoughtSignature;
        this.functionCallId = functionCallId;
        this.functionName = functionName;
        this.functionArgs = functionArgs;
        this.functionResponse = functionResponse;
    }

    @NonNull
    public static YoGeminiPart text(@NonNull String text) {
        Objects.requireNonNull(text, "text");
        return new YoGeminiPart(Type.TEXT, text, null, null, null, null, null, null, null);
    }

    @NonNull
    public static YoGeminiPart thought(@NonNull String text) {
        return thought(text, null);
    }

    @NonNull
    public static YoGeminiPart thought(@NonNull String text, @Nullable String thoughtSignature) {
        Objects.requireNonNull(text, "text");
        return new YoGeminiPart(
                Type.THOUGHT, text, null, null, blankToNull(thoughtSignature), null, null, null, null);
    }

    @NonNull
    public static YoGeminiPart inlineData(@NonNull String mimeType, @NonNull String base64Data) {
        String mime = requireText(mimeType, "mimeType");
        String payload = requireText(base64Data, "base64Data");
        return new YoGeminiPart(Type.INLINE_DATA, null, mime, payload, null, null, null, null, null);
    }

    @NonNull
    public static YoGeminiPart inlineData(@NonNull String mimeType, @NonNull byte[] bytes) {
        Objects.requireNonNull(bytes, "bytes");
        if (bytes.length == 0) {
            throw new IllegalArgumentException("bytes must not be empty");
        }
        return inlineData(mimeType, encodeBase64(bytes));
    }

    @NonNull
    public static YoGeminiPart functionCall(@NonNull String name, @Nullable JSONObject args) {
        return functionCall(null, name, args, null);
    }

    @NonNull
    public static YoGeminiPart functionCall(
            @Nullable String id,
            @NonNull String name,
            @Nullable JSONObject args) {
        return functionCall(id, name, args, null);
    }

    @NonNull
    public static YoGeminiPart functionCall(
            @Nullable String id,
            @NonNull String name,
            @Nullable JSONObject args,
            @Nullable String thoughtSignature) {
        String fnName = requireText(name, "name");
        JSONObject copiedArgs = args == null ? new JSONObject() : copy(args);
        return new YoGeminiPart(
                Type.FUNCTION_CALL,
                null,
                null,
                null,
                blankToNull(thoughtSignature),
                blankToNull(id),
                fnName,
                copiedArgs,
                null);
    }

    @NonNull
    public static YoGeminiPart functionResponse(@NonNull String name, @NonNull JSONObject response) {
        return functionResponse(null, name, response);
    }

    @NonNull
    public static YoGeminiPart functionResponse(
            @Nullable String id,
            @NonNull String name,
            @NonNull JSONObject response) {
        String fnName = requireText(name, "name");
        Objects.requireNonNull(response, "response");
        return new YoGeminiPart(
                Type.FUNCTION_RESPONSE,
                null,
                null,
                null,
                null,
                blankToNull(id),
                fnName,
                null,
                copy(response));
    }

    @NonNull
    public Type type() {
        return type;
    }

    public boolean isThought() {
        return type == Type.THOUGHT;
    }

    @Nullable
    public String text() {
        return text;
    }

    @Nullable
    public String mimeType() {
        return mimeType;
    }

    @Nullable
    public String data() {
        return data;
    }

    @Nullable
    public String thoughtSignature() {
        return thoughtSignature;
    }

    @Nullable
    public String functionCallId() {
        return functionCallId;
    }

    @Nullable
    public String functionName() {
        return functionName;
    }

    @Nullable
    public JSONObject functionArgs() {
        return functionArgs == null ? null : copy(functionArgs);
    }

    @Nullable
    public JSONObject functionResponse() {
        return functionResponse == null ? null : copy(functionResponse);
    }

    private static String requireText(@Nullable String value, String name) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(name + " is required");
        }
        return value.trim();
    }

    @Nullable
    private static String blankToNull(@Nullable String value) {
        return value == null || value.isBlank() ? null : value.trim();
    }

    private static JSONObject copy(JSONObject json) {
        try {
            return new JSONObject(json.toString());
        } catch (JSONException exception) {
            throw new IllegalArgumentException("Invalid JSON object", exception);
        }
    }

    @NonNull
    private static String encodeBase64(@NonNull byte[] data) {
        StringBuilder out = new StringBuilder(((data.length + 2) / 3) * 4);
        int index = 0;
        while (index + 2 < data.length) {
            int chunk = ((data[index] & 0xFF) << 16)
                    | ((data[index + 1] & 0xFF) << 8)
                    | (data[index + 2] & 0xFF);
            out.append(BASE64_ALPHABET.charAt((chunk >> 18) & 0x3F))
                    .append(BASE64_ALPHABET.charAt((chunk >> 12) & 0x3F))
                    .append(BASE64_ALPHABET.charAt((chunk >> 6) & 0x3F))
                    .append(BASE64_ALPHABET.charAt(chunk & 0x3F));
            index += 3;
        }
        int rest = data.length - index;
        if (rest == 1) {
            int chunk = (data[index] & 0xFF) << 16;
            out.append(BASE64_ALPHABET.charAt((chunk >> 18) & 0x3F))
                    .append(BASE64_ALPHABET.charAt((chunk >> 12) & 0x3F))
                    .append("==");
        } else if (rest == 2) {
            int chunk = ((data[index] & 0xFF) << 16) | ((data[index + 1] & 0xFF) << 8);
            out.append(BASE64_ALPHABET.charAt((chunk >> 18) & 0x3F))
                    .append(BASE64_ALPHABET.charAt((chunk >> 12) & 0x3F))
                    .append(BASE64_ALPHABET.charAt((chunk >> 6) & 0x3F))
                    .append('=');
        }
        return out.toString();
    }
}
