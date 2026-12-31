package com.yovo.lib_ai.realtime;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.yovo.lib_ai.error.YoAiErrorKind;
import com.yovo.lib_ai.error.YoAiHttpException;
import com.yovo.lib_ai.error.YoAiProtocolException;
import com.yovo.lib_ai.internal.protocol.UsageFields;

import org.json.JSONException;
import org.json.JSONObject;

import java.util.Arrays;
import java.util.Locale;

/**
 * 实时语音与 Live Sessions 共用的包内纯编解码工具：
 * Base64 编解码、JSON 对象校验、错误分类与用量读取。
 */
final class RealtimeWireCodec {

    static final String HEADER_AUTHORIZATION = "Authorization";

    private static final char[] ENCODE_TABLE =
            "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/".toCharArray();
    private static final byte[] DECODE_TABLE = new byte[128];

    static {
        Arrays.fill(DECODE_TABLE, (byte) -1);
        for (int i = 0; i < ENCODE_TABLE.length; i++) {
            DECODE_TABLE[ENCODE_TABLE[i]] = (byte) i;
        }
    }

    private RealtimeWireCodec() {
    }

    @NonNull
    static JSONObject objectOf(@NonNull String text) throws YoAiProtocolException {
        if (text.isBlank()) {
            throw new YoAiProtocolException("WebSocket 帧是空的", text);
        }
        try {
            return new JSONObject(text);
        } catch (JSONException exception) {
            throw new YoAiProtocolException("WebSocket 帧不是 JSON 对象", text, exception);
        }
    }

    @NonNull
    static byte[] decodeAudioDelta(
            @NonNull JSONObject frame,
            @NonNull String raw,
            @NonNull String eventName) throws YoAiProtocolException {
        String delta = frame.optString("delta", "");
        if (delta.isEmpty()) {
            throw new YoAiProtocolException(eventName + " 缺少 delta", raw);
        }
        return unbase64(delta);
    }

    @Nullable
    static String itemIdOf(@NonNull JSONObject frame) {
        String id = frame.optString("item_id", "");
        return id.isEmpty() ? null : id;
    }

    @Nullable
    static String responseIdOf(@NonNull JSONObject frame) {
        String id = frame.optString("response_id", "");
        if (!id.isEmpty()) {
            return id;
        }
        JSONObject response = frame.optJSONObject("response");
        if (response != null) {
            id = response.optString("id", "");
            if (!id.isEmpty()) {
                return id;
            }
        }
        return null;
    }

    static int contentIndexOf(@NonNull JSONObject frame) {
        if (!frame.has("content_index") || frame.isNull("content_index")) {
            return 0;
        }
        return Math.max(0, frame.optInt("content_index", 0));
    }

    /**
     * 解析服务端错误帧。可选忽略全双工打断时序竞态引发的良性错误（如
     * {@code response_cancel_not_active} 或截断越界），返回 {@code null} 以免中断当前通话。
     */
    @Nullable
    static YoRealtimeOutput.Failed errorOf(@NonNull JSONObject frame, boolean ignoreBargeInRaces) {
        JSONObject error = frame.optJSONObject("error");
        String type = error == null ? "" : error.optString("type", "");
        if (type.isBlank() && error != null) {
            type = error.optString("status", "");
        }
        String code = error == null ? "" : scalarText(error.opt("code"));
        String message = error == null ? "" : error.optString("message", "");
        if (ignoreBargeInRaces && isBenignRaceError(code, message)) {
            return null;
        }
        if (message.isBlank()) {
            message = frame.optString("message", "");
        }
        if (message.isBlank()) {
            message = code;
        }
        if (message.isBlank()) {
            message = type;
        }
        if (message.isBlank()) {
            message = "服务端返回了未说明的错误";
        }
        long retryAfterMs = parseRetryAfterMs(error, frame);
        return new YoRealtimeOutput.Failed(errorKindOf(type, code, message), message, retryAfterMs);
    }

    @NonNull
    static YoAiErrorKind errorKindOf(
            @Nullable String type,
            @Nullable String code,
            @Nullable String message) {
        String haystack = (nullToEmpty(type) + ' ' + nullToEmpty(code) + ' ' + nullToEmpty(message))
                .toLowerCase(Locale.ROOT);
        if (containsAny(haystack, "api_key", "apikey", "authentication", "unauthenticated",
                "unauthorized", "invalid_key", "bearer")) {
            return YoAiErrorKind.AUTHENTICATION;
        }
        if (containsAny(haystack, "permission", "forbidden", "not_allowed", "not allowed")) {
            return YoAiErrorKind.PERMISSION;
        }
        if (containsAny(haystack, "resource_exhausted", "rate_limit", "rate limit",
                "too_many", "too many requests") || hasWordToken(haystack, "429")) {
            return YoAiErrorKind.RATE_LIMITED;
        }
        if (containsAny(haystack, "quota", "billing", "insufficient")) {
            return YoAiErrorKind.QUOTA;
        }
        if (containsAny(haystack, "not_found", "not found", "model_not_found", "unknown_model")) {
            return YoAiErrorKind.NOT_FOUND;
        }
        if (containsAny(haystack, "invalid_request", "invalid_argument", "invalid_value",
                "invalid_parameter", "invalidparameter", "invalid_param", "invalid param",
                "invalid_schema", "invalid schema",
                "bad_request", "missing_required", "<400>", "is not supported", "unsupported")) {
            return YoAiErrorKind.BAD_REQUEST;
        }
        if (containsAny(haystack, "server_error", "internal", "overloaded", "unavailable")) {
            return YoAiErrorKind.SERVER;
        }
        return YoAiErrorKind.UNKNOWN;
    }

    private static long parseRetryAfterMs(@Nullable JSONObject error, @NonNull JSONObject frame) {
        long parsed = parseRetryAfterFromObject(error);
        if (parsed >= 0L) {
            return parsed;
        }
        return parseRetryAfterFromObject(frame);
    }

    private static long parseRetryAfterFromObject(@Nullable JSONObject obj) {
        if (obj == null) {
            return -1L;
        }
        for (String key : new String[] {"retry_after_ms", "retryAfterMs"}) {
            if (obj.has(key) && !obj.isNull(key)) {
                long ms = parseDurationMillis(obj.opt(key));
                if (ms > 0L) {
                    return ms;
                }
            }
        }
        for (String key : new String[] {"retry_after", "retryAfter", "retryDelay", "retry_delay"}) {
            if (obj.has(key) && !obj.isNull(key)) {
                Object raw = obj.opt(key);
                if (raw instanceof Number number) {
                    double seconds = number.doubleValue();
                    if (Double.isFinite(seconds) && seconds >= 0.0d) {
                        return Math.round(seconds * 1000.0d);
                    }
                } else {
                    String text = String.valueOf(raw).trim();
                    if (!text.isEmpty()) {
                        long httpParsed = YoAiHttpException.parseRetryAfterMs(text);
                        if (httpParsed >= 0L) {
                            return httpParsed;
                        }
                        long durationParsed = parseDurationMillis(text);
                        if (durationParsed > 0L) {
                            return durationParsed;
                        }
                    }
                }
            }
        }
        return -1L;
    }

    private static boolean hasWordToken(@NonNull String haystack, @NonNull String token) {
        int start = 0;
        while ((start = haystack.indexOf(token, start)) >= 0) {
            int end = start + token.length();
            boolean leftBoundary = start == 0 || !Character.isLetterOrDigit(haystack.charAt(start - 1));
            boolean rightBoundary = end == haystack.length() || !Character.isLetterOrDigit(haystack.charAt(end));
            if (leftBoundary && rightBoundary) {
                return true;
            }
            start = end;
        }
        return false;
    }

    @Nullable
    static YoRealtimeUsage readUsage(@Nullable JSONObject usage) {
        if (usage == null) {
            return null;
        }
        int input = UsageFields.intOrZero(usage, "input_tokens", "prompt_tokens", "promptTokenCount");
        int output = UsageFields.intOrZero(
                usage, "output_tokens", "completion_tokens", "responseTokenCount", "candidatesTokenCount");
        Integer total = UsageFields.firstInt(usage, "total_tokens", "totalTokenCount");
        Integer cached = UsageFields.cachedTokens(usage);
        if (cached == null) {
            cached = UsageFields.firstInt(usage, "cachedContentTokenCount");
        }
        return new YoRealtimeUsage(
                input,
                output,
                total == null ? input + output : total,
                cached,
                UsageFields.cost(usage));
    }

    /**
     * 解析 Google Protobuf Duration 字符串（例如 {@code "30s"}、{@code "15.5s"}、{@code "500ms"}、
     * {@code "1m30s"}）或毫秒数字，无法解析返回 {@code 0}。
     */
    static long parseDurationMillis(@Nullable Object raw) {
        if (raw == null || raw == JSONObject.NULL) {
            return 0L;
        }
        if (raw instanceof Number number) {
            return Math.max(0L, number.longValue());
        }
        String text = String.valueOf(raw).trim().toLowerCase(Locale.ROOT);
        if (text.isEmpty()) {
            return 0L;
        }
        try {
            if (text.endsWith("ms")) {
                return Math.max(0L, Math.round(Double.parseDouble(text.substring(0, text.length() - 2).trim())));
            }
            if (text.contains("m") && text.endsWith("s")) {
                int mIndex = text.indexOf('m');
                double minutes = Double.parseDouble(text.substring(0, mIndex).trim());
                String secPart = text.substring(mIndex + 1, text.length() - 1).trim();
                double seconds = secPart.isEmpty() ? 0.0d : Double.parseDouble(secPart);
                return Math.max(0L, Math.round((minutes * 60.0d + seconds) * 1000.0d));
            }
            if (text.endsWith("s")) {
                double seconds = Double.parseDouble(text.substring(0, text.length() - 1).trim());
                return Math.max(0L, Math.round(seconds * 1000.0d));
            }
            return Math.max(0L, Math.round(Double.parseDouble(text)));
        } catch (NumberFormatException ignored) {
            return 0L;
        }
    }

    /**
     * 对 WebSocket URL 中的敏感查询参数（如 {@code ?key=...}）脱敏，避免密钥进入诊断日志。
     */
    @NonNull
    static String redactUrl(@NonNull String url) {
        int queryStart = url.indexOf('?');
        if (queryStart < 0) {
            return url;
        }
        String base = url.substring(0, queryStart);
        String query = url.substring(queryStart + 1);
        String[] parts = query.split("&");
        StringBuilder out = new StringBuilder(url.length());
        out.append(base).append('?');
        for (int i = 0; i < parts.length; i++) {
            if (i > 0) {
                out.append('&');
            }
            String part = parts[i];
            int eq = part.indexOf('=');
            if (eq > 0) {
                String name = part.substring(0, eq).toLowerCase(Locale.ROOT);
                if ("key".equals(name) || "api_key".equals(name) || "token".equals(name)) {
                    out.append(part, 0, eq + 1).append("***");
                    continue;
                }
            }
            out.append(part);
        }
        return out.toString();
    }

    static void putIfPresent(
            @NonNull JSONObject json,
            @NonNull String key,
            @Nullable String value) throws JSONException {
        if (value != null) {
            json.put(key, value);
        }
    }

    @NonNull
    static String scalarText(@Nullable Object value) {
        if (value == null || value == JSONObject.NULL) {
            return "";
        }
        return String.valueOf(value);
    }

    @NonNull
    static JSONObject encodeGaFormat(@NonNull YoRealtimeAudioFormat format) throws JSONException {
        return switch (format.encoding()) {
            case PCM16 -> new JSONObject().put("type", "audio/pcm").put("rate", format.sampleRateHz());
            case PCMU -> new JSONObject().put("type", "audio/pcmu");
            case PCMA -> new JSONObject().put("type", "audio/pcma");
        };
    }

    static void encodeInto(@NonNull byte[] data, @NonNull StringBuilder out) {
        int len = data.length;
        if (len == 0) {
            return;
        }
        out.ensureCapacity(out.length() + ((len + 2) / 3) * 4);
        int index = 0;
        int limit = len - 2;
        while (index < limit) {
            int chunk = ((data[index] & 0xFF) << 16)
                    | ((data[index + 1] & 0xFF) << 8)
                    | (data[index + 2] & 0xFF);
            out.append(ENCODE_TABLE[(chunk >> 18) & 0x3F])
                    .append(ENCODE_TABLE[(chunk >> 12) & 0x3F])
                    .append(ENCODE_TABLE[(chunk >> 6) & 0x3F])
                    .append(ENCODE_TABLE[chunk & 0x3F]);
            index += 3;
        }
        int rest = len - index;
        if (rest == 1) {
            int chunk = (data[index] & 0xFF) << 16;
            out.append(ENCODE_TABLE[(chunk >> 18) & 0x3F])
                    .append(ENCODE_TABLE[(chunk >> 12) & 0x3F])
                    .append("==");
        } else if (rest == 2) {
            int chunk = ((data[index] & 0xFF) << 16) | ((data[index + 1] & 0xFF) << 8);
            out.append(ENCODE_TABLE[(chunk >> 18) & 0x3F])
                    .append(ENCODE_TABLE[(chunk >> 12) & 0x3F])
                    .append(ENCODE_TABLE[(chunk >> 6) & 0x3F])
                    .append('=');
        }
    }

    @NonNull
    static String base64(@NonNull byte[] data) {
        if (data.length == 0) {
            return "";
        }
        StringBuilder out = new StringBuilder(((data.length + 2) / 3) * 4);
        encodeInto(data, out);
        return out.toString();
    }

    @NonNull
    static byte[] unbase64(@NonNull String text) throws YoAiProtocolException {
        int len = text.length();
        int cleanLen = 0;
        char last = 0;
        char secondLast = 0;
        for (int i = 0; i < len; i++) {
            char c = text.charAt(i);
            if (c == ' ' || c == '\n' || c == '\r' || c == '\t') {
                continue;
            }
            secondLast = last;
            last = c;
            cleanLen++;
        }
        if (cleanLen == 0) {
            return new byte[0];
        }
        if ((cleanLen & 3) != 0) {
            throw new YoAiProtocolException("base64 长度不是 4 的倍数", text);
        }
        int padding = 0;
        if (last == '=') {
            padding = (secondLast == '=') ? 2 : 1;
        }
        int payloadEnd = cleanLen - padding;
        byte[] out = new byte[(cleanLen >>> 2) * 3 - padding];
        int outIndex = 0;
        int cleanPos = 0;
        int chunk = 0;
        int quartetPos = 0;
        for (int i = 0; i < len; i++) {
            char symbol = text.charAt(i);
            if (symbol == ' ' || symbol == '\n' || symbol == '\r' || symbol == '\t') {
                continue;
            }
            int value;
            if (cleanPos >= payloadEnd) {
                if (symbol != '=') {
                    throw new YoAiProtocolException("base64 的填充字符位置不合法", text);
                }
                value = 0;
            } else {
                if (symbol >= 128 || (value = DECODE_TABLE[symbol]) < 0) {
                    throw new YoAiProtocolException("base64 含非法字符 '" + symbol + "'", text);
                }
            }
            chunk = (chunk << 6) | value;
            cleanPos++;
            if (++quartetPos == 4) {
                if (outIndex < out.length) {
                    out[outIndex++] = (byte) ((chunk >> 16) & 0xFF);
                }
                if (outIndex < out.length) {
                    out[outIndex++] = (byte) ((chunk >> 8) & 0xFF);
                }
                if (outIndex < out.length) {
                    out[outIndex++] = (byte) (chunk & 0xFF);
                }
                chunk = 0;
                quartetPos = 0;
            }
        }
        return out;
    }

    private static boolean isBenignRaceError(@NonNull String code, @NonNull String message) {
        String lowerCode = code.toLowerCase(Locale.ROOT);
        String lowerMsg = message.toLowerCase(Locale.ROOT);
        if ("response_cancel_not_active".equals(lowerCode)
                || lowerMsg.contains("cannot cancel response")
                || lowerMsg.contains("before response.created")
                || lowerMsg.contains("no active response found")) {
            return true;
        }
        if ("conversation_already_has_active_response".equals(lowerCode)
                || lowerMsg.contains("already has an active response")) {
            return true;
        }
        if ("invalid_value".equals(lowerCode)) {
            return lowerMsg.contains("audio_end_ms") && lowerMsg.contains("already shorter");
        }
        return false;
    }

    private static boolean containsAny(@NonNull String haystack, @NonNull String... needles) {
        for (String needle : needles) {
            if (haystack.contains(needle)) {
                return true;
            }
        }
        return false;
    }

    @NonNull
    private static String nullToEmpty(@Nullable String value) {
        return value == null ? "" : value;
    }
}
