package com.yovo.biz_agent.internal.kernel.security;

import androidx.annotation.NonNull;

import java.util.regex.Pattern;

/**
 * 凭据与密钥脱敏器：确保 API Key / Bearer Token 绝不泄漏至日志、快照、会话与记忆库。
 * <p>前缀负向后行断言不包含 {@code _}，以正确拦截内嵌在下划线分隔文本中的密钥；
 * 同时对主体长度施加上限（256 字符），覆盖真实密钥长度并避免吞噬超长下划线分隔载荷。</p>
 */
public final class SecretRedactor {

    private static final Pattern OPENAI_KEY =
            Pattern.compile("(?<![A-Za-z0-9-])sk-(?:proj-|ant-|live-)?[A-Za-z0-9_-]{16,256}");
    private static final Pattern GEMINI_KEY =
            Pattern.compile("(?<![A-Za-z0-9-])AIza[A-Za-z0-9_-]{30,256}");
    private static final Pattern BEARER_TOKEN = Pattern.compile("(?i)Bearer\\s+[A-Za-z0-9._-]{16,}");
    private static final Pattern JSON_API_KEY =
            Pattern.compile("(?i)([\"']api[_-]?key[\"']\\s*:\\s*[\"'])[^\"']+([\"'])");
    private static final Pattern GENERIC_API_KEY =
            Pattern.compile("(?i)(api[_-]?key\\s*[:=]\\s*['\"]?)[A-Za-z0-9._-]{12,}");

    private SecretRedactor() {
    }

    @NonNull
    public static String redact(@NonNull String input) {
        if (input.isEmpty()) {
            return input;
        }
        String out = OPENAI_KEY.matcher(input).replaceAll("sk-***REDACTED***");
        out = GEMINI_KEY.matcher(out).replaceAll("AIza***REDACTED***");
        out = BEARER_TOKEN.matcher(out).replaceAll("Bearer ***REDACTED***");
        out = JSON_API_KEY.matcher(out).replaceAll("$1***REDACTED***$2");
        out = GENERIC_API_KEY.matcher(out).replaceAll("$1***REDACTED***");
        return out;
    }
}
