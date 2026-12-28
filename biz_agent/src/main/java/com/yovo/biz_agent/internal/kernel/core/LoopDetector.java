package com.yovo.biz_agent.internal.kernel.core;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.yovo.biz_agent.model.tool.ToolInvocationState;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import org.json.JSONTokener;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Iterator;
import java.util.List;
import java.util.Objects;

/**
 * 防死循环检测器：
 * <ul>
 *   <li>基于 {@code (toolName, canonicalSortedArgsHash)} 识别键顺序无关的重复工具调用；</li>
 *   <li>同步追踪连续 {@code SCHEMA_VALIDATION_ERROR} 计数；</li>
 *   <li>连续第 3 次重复返回 {@link Action#WARN_AND_CORRECT} 注入纠偏提示；第 4 次重复返回 {@link Action#TRIP_BREAKER} 强制熔断。</li>
 * </ul>
 */
public final class LoopDetector {

    public static final int WARN_THRESHOLD = 3;
    public static final int TRIP_BREAKER_THRESHOLD = 4;
    private static final String SCHEMA_VALIDATION_ERROR_CODE = "SCHEMA_VALIDATION_ERROR";

    public enum Action {
        OK,
        WARN_AND_CORRECT,
        TRIP_BREAKER
    }

    public record DetectionResult(
            @NonNull Action action,
            @Nullable String correctionPrompt,
            @Nullable String reason) {

        public static final DetectionResult OK_RESULT = new DetectionResult(Action.OK, null, null);

        public DetectionResult {
            Objects.requireNonNull(action, "action");
        }
    }

    @Nullable
    private String lastCallSignature;
    private int consecutiveSameCallCount;
    private int consecutiveSchemaErrorCount;

    /** 记录一次即将执行的工具调用并评估是否陷入重复参数死循环。 */
    @NonNull
    public synchronized DetectionResult recordToolCall(
            @NonNull String toolName,
            @NonNull String rawArgumentsJson) {
        Objects.requireNonNull(toolName, "toolName");
        Objects.requireNonNull(rawArgumentsJson, "rawArgumentsJson");

        String argsHash = canonicalArgsHash(rawArgumentsJson);
        String signature = toolName + "|" + argsHash;
        if (signature.equals(lastCallSignature)) {
            consecutiveSameCallCount++;
        } else {
            lastCallSignature = signature;
            consecutiveSameCallCount = 1;
        }

        if (consecutiveSameCallCount >= TRIP_BREAKER_THRESHOLD) {
            return new DetectionResult(
                    Action.TRIP_BREAKER,
                    null,
                    "Repeated identical tool call tripped loop breaker ("
                            + consecutiveSameCallCount + "x): " + toolName);
        }
        if (consecutiveSameCallCount == WARN_THRESHOLD) {
            return new DetectionResult(
                    Action.WARN_AND_CORRECT,
                    "System loop warning: you have invoked tool '" + toolName
                            + "' with identical arguments " + consecutiveSameCallCount
                            + " consecutive times. Do NOT repeat the same call; either change your arguments, "
                            + "choose a different tool, or synthesize a final answer from existing observations.",
                    "Repeated identical tool call warning (" + consecutiveSameCallCount + "x): " + toolName);
        }
        return DetectionResult.OK_RESULT;
    }

    /** 记录单次工具执行结果，追踪连续 {@code SCHEMA_VALIDATION_ERROR} 计数。 */
    @NonNull
    public synchronized DetectionResult recordToolOutcome(
            @NonNull String toolName,
            @NonNull ToolInvocationState state,
            @Nullable String errorCode) {
        Objects.requireNonNull(toolName, "toolName");
        Objects.requireNonNull(state, "state");

        boolean isSchemaError = state == ToolInvocationState.SCHEMA_ERROR
                || SCHEMA_VALIDATION_ERROR_CODE.equals(errorCode);
        if (!isSchemaError) {
            consecutiveSchemaErrorCount = 0;
            return DetectionResult.OK_RESULT;
        }

        consecutiveSchemaErrorCount++;
        if (consecutiveSchemaErrorCount >= TRIP_BREAKER_THRESHOLD) {
            return new DetectionResult(
                    Action.TRIP_BREAKER,
                    null,
                    "Consecutive SCHEMA_VALIDATION_ERROR tripped loop breaker ("
                            + consecutiveSchemaErrorCount + "x): " + toolName);
        }
        if (consecutiveSchemaErrorCount == WARN_THRESHOLD) {
            return new DetectionResult(
                    Action.WARN_AND_CORRECT,
                    "System schema warning: tool '" + toolName + "' has failed JSON Schema validation "
                            + consecutiveSchemaErrorCount
                            + " consecutive times. Carefully check required parameter names and types, "
                            + "or stop calling this tool and answer the user directly.",
                    "Consecutive SCHEMA_VALIDATION_ERROR warning (" + consecutiveSchemaErrorCount + "x): " + toolName);
        }
        return DetectionResult.OK_RESULT;
    }

    public synchronized int consecutiveSameCallCount() {
        return consecutiveSameCallCount;
    }

    public synchronized int consecutiveSchemaErrorCount() {
        return consecutiveSchemaErrorCount;
    }

    public synchronized void reset() {
        lastCallSignature = null;
        consecutiveSameCallCount = 0;
        consecutiveSchemaErrorCount = 0;
    }

    /** 计算键排序无关的规范化 JSON 参数 SHA-256 摘要。 */
    @NonNull
    public static String canonicalArgsHash(@NonNull String rawArgumentsJson) {
        Objects.requireNonNull(rawArgumentsJson, "rawArgumentsJson");
        String canonical = canonicalizeJson(rawArgumentsJson);
        return sha256Hex(canonical);
    }

    @NonNull
    static String canonicalizeJson(@NonNull String raw) {
        String trimmed = raw.trim();
        if (trimmed.isEmpty()) {
            return "{}";
        }
        try {
            Object parsed = new JSONTokener(trimmed).nextValue();
            StringBuilder sb = new StringBuilder(trimmed.length());
            appendCanonicalValue(parsed, sb);
            return sb.toString();
        } catch (JSONException ignored) {
            return trimmed;
        }
    }

    private static void appendCanonicalValue(@Nullable Object value, @NonNull StringBuilder out)
            throws JSONException {
        if (value == null || value == JSONObject.NULL) {
            out.append("null");
            return;
        }
        if (value instanceof JSONObject obj) {
            List<String> keys = new ArrayList<>();
            Iterator<String> it = obj.keys();
            while (it.hasNext()) {
                keys.add(it.next());
            }
            Collections.sort(keys);
            out.append('{');
            for (int i = 0; i < keys.size(); i++) {
                if (i > 0) {
                    out.append(',');
                }
                String key = keys.get(i);
                out.append(JSONObject.quote(key)).append(':');
                appendCanonicalValue(obj.get(key), out);
            }
            out.append('}');
            return;
        }
        if (value instanceof JSONArray arr) {
            out.append('[');
            for (int i = 0; i < arr.length(); i++) {
                if (i > 0) {
                    out.append(',');
                }
                appendCanonicalValue(arr.get(i), out);
            }
            out.append(']');
            return;
        }
        if (value instanceof String s) {
            out.append(JSONObject.quote(s));
            return;
        }
        out.append(value);
    }

    @NonNull
    private static String sha256Hex(@NonNull String input) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] digest = md.digest(input.getBytes(StandardCharsets.UTF_8));
            StringBuilder hex = new StringBuilder(digest.length * 2);
            for (byte b : digest) {
                int v = b & 0xFF;
                if (v < 0x10) {
                    hex.append('0');
                }
                hex.append(Integer.toHexString(v));
            }
            return hex.toString();
        } catch (NoSuchAlgorithmException e) {
            return Integer.toHexString(input.hashCode());
        }
    }
}
