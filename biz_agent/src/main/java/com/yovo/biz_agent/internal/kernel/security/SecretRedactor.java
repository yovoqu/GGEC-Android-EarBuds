package com.yovo.biz_agent.internal.kernel.security;

import androidx.annotation.NonNull;

import java.util.regex.Pattern;

/**
 * 凭据与密钥脱敏器：确保 API Key / Bearer Token / JWT / 云凭据 / PEM 私钥绝不泄漏至日志、快照、会话与记忆库。
 * <p>前缀负向后行断言不包含 {@code _}，以正确拦截内嵌在下划线分隔文本中的密钥；
 * 同时对主体长度施加上限（256 字符），覆盖真实密钥长度并避免吞噬超长下划线分隔载荷。</p>
 */
public final class SecretRedactor {

    private static final Pattern PEM_PRIVATE_KEY = Pattern.compile(
            "-----BEGIN [A-Z0-9 ]*PRIVATE KEY-----[\\s\\S]*?-----END [A-Z0-9 ]*PRIVATE KEY-----");
    private static final Pattern ANTHROPIC_KEY =
            Pattern.compile("(?<![A-Za-z0-9-])sk-ant-[A-Za-z0-9_-]{12,256}");
    private static final Pattern OPENAI_KEY =
            Pattern.compile("(?<![A-Za-z0-9-])sk-(?:proj-|live-|svcacct-)?[A-Za-z0-9_-]{16,256}");
    private static final Pattern GOOGLE_KEY =
            Pattern.compile("(?<![A-Za-z0-9-])AIza[A-Za-z0-9_-]{30,256}");
    private static final Pattern AWS_ACCESS_KEY =
            Pattern.compile("(?<![A-Za-z0-9])AKIA[0-9A-Z]{16}(?![A-Za-z0-9])");
    private static final Pattern GITHUB_TOKEN =
            Pattern.compile("(?<![A-Za-z0-9-])(gh[pousr]_)[A-Za-z0-9_]{20,256}");
    private static final Pattern BEARER_TOKEN =
            Pattern.compile("(?i)Bearer\\s+[A-Za-z0-9._~+/=-]{16,}");
    private static final Pattern JWT_TOKEN = Pattern.compile(
            "(?<![A-Za-z0-9_-])eyJ[A-Za-z0-9_-]{4,}\\.eyJ[A-Za-z0-9_-]{4,}\\.[A-Za-z0-9_-]{8,}(?![A-Za-z0-9_-])");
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
        String out = PEM_PRIVATE_KEY.matcher(input)
                .replaceAll("-----BEGIN PRIVATE KEY-----***REDACTED***-----END PRIVATE KEY-----");
        out = ANTHROPIC_KEY.matcher(out).replaceAll("sk-ant-***REDACTED***");
        out = OPENAI_KEY.matcher(out).replaceAll("sk-***REDACTED***");
        out = GOOGLE_KEY.matcher(out).replaceAll("AIza***REDACTED***");
        out = AWS_ACCESS_KEY.matcher(out).replaceAll("AKIA***REDACTED***");
        out = GITHUB_TOKEN.matcher(out).replaceAll("$1***REDACTED***");
        out = BEARER_TOKEN.matcher(out).replaceAll("Bearer ***REDACTED***");
        out = JWT_TOKEN.matcher(out).replaceAll("jwt.***REDACTED***");
        out = JSON_API_KEY.matcher(out).replaceAll("$1***REDACTED***$2");
        out = GENERIC_API_KEY.matcher(out).replaceAll("$1***REDACTED***");
        return out;
    }
}
