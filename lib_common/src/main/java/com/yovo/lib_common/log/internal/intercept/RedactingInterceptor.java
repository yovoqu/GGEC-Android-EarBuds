package com.yovo.lib_common.log.internal.intercept;

import androidx.annotation.NonNull;

import com.yovo.lib_common.log.model.LogInterceptor;
import com.yovo.lib_common.log.model.LogRecord;

import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * 消息与上下文 PII / 密钥脱敏：邮箱、Bearer、OpenAI/Gemini 密钥、键值对凭据、长数字串。
 */
public final class RedactingInterceptor implements LogInterceptor {

    private static final Pattern EMAIL = Pattern.compile(
            "[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\\.[A-Za-z]{2,}");
    private static final Pattern BEARER = Pattern.compile(
            "(?i)bearer\\s+[A-Za-z0-9._~+/-]+=*");
    private static final Pattern OPENAI_KEY = Pattern.compile(
            "(?<![A-Za-z0-9-])sk-[A-Za-z0-9_-]{12,256}");
    private static final Pattern GEMINI_KEY = Pattern.compile(
            "(?<![A-Za-z0-9-])AIza[0-9A-Za-z_-]{20,256}");
    private static final Pattern JSON_SECRET = Pattern.compile(
            "(?i)(\"(?:api_?key|access_?token|refresh_?token|secret|password|passwd|psk|authorization)\"\\s*:\\s*\")([^\"]*)(\")");
    private static final Pattern KV_SECRET = Pattern.compile(
            "(?i)((?:api_?key|access_?token|refresh_?token|secret|password|passwd|psk|authorization)\\s*[=:]\\s*)([^\\s,;}\"']+)");
    private static final Pattern LONG_DIGITS = Pattern.compile("\\b\\d{16,}\\b");

    private static final String REDACTED = "[REDACTED]";

    @Override
    @NonNull
    public LogRecord intercept(@NonNull LogRecord record) {
        String message = record.message();
        String redactedMessage = redactText(message);

        Map<String, String> originalContext = record.context();
        Map<String, String> redactedContext = originalContext;
        boolean contextChanged = false;
        if (!originalContext.isEmpty()) {
            Map<String, String> copy = new LinkedHashMap<>(originalContext.size());
            for (Map.Entry<String, String> entry : originalContext.entrySet()) {
                String key = entry.getKey();
                String val = entry.getValue();
                String nextVal = isSensitiveKey(key) ? REDACTED : redactText(val);
                if (!nextVal.equals(val)) {
                    contextChanged = true;
                }
                copy.put(key, nextVal);
            }
            if (contextChanged) {
                redactedContext = copy;
            }
        }

        if (redactedMessage.equals(message) && !contextChanged) {
            return record;
        }
        return new LogRecord(
                record.timestampMillis(),
                record.level(),
                record.tag(),
                redactedMessage,
                record.threadName(),
                record.threadId(),
                record.throwable(),
                redactedContext);
    }

    @NonNull
    static String redactText(@NonNull String input) {
        if (input.isEmpty()) {
            return input;
        }
        String out = EMAIL.matcher(input).replaceAll(REDACTED);
        out = BEARER.matcher(out).replaceAll("bearer " + REDACTED);
        out = OPENAI_KEY.matcher(out).replaceAll("sk-" + REDACTED);
        out = GEMINI_KEY.matcher(out).replaceAll("AIza" + REDACTED);
        out = JSON_SECRET.matcher(out).replaceAll("$1" + REDACTED + "$3");
        out = KV_SECRET.matcher(out).replaceAll("$1" + REDACTED);
        out = LONG_DIGITS.matcher(out).replaceAll(REDACTED);
        return out;
    }

    private static boolean isSensitiveKey(@NonNull String key) {
        String lower = key.toLowerCase(Locale.ROOT);
        return lower.contains("password")
                || lower.contains("passwd")
                || lower.contains("secret")
                || lower.contains("token")
                || lower.contains("api_key")
                || lower.contains("apikey")
                || lower.contains("authorization")
                || lower.equals("psk");
    }
}
