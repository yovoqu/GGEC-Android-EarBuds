package com.yovo.biz_agent.internal.kernel.core;

import androidx.annotation.NonNull;

import java.util.regex.Pattern;

/**
 * 内核本地轻量凭据脱敏器（零跨引擎包依赖，保障最终输出与错误文本不泄漏密钥）。
 */
final class CoreTextRedactor {

    private static final Pattern OPENAI_KEY =
            Pattern.compile("\\bsk-(?:proj-|ant-|live-)?[A-Za-z0-9_-]{16,}\\b");
    private static final Pattern BEARER_TOKEN =
            Pattern.compile("(?i)Bearer\\s+[A-Za-z0-9._-]{16,}");
    private static final Pattern GENERIC_API_KEY =
            Pattern.compile("(?i)(api[_-]?key\\s*[:=]\\s*['\"]?)[A-Za-z0-9._-]{12,}");

    private CoreTextRedactor() {
    }

    @NonNull
    static String redact(@NonNull String input) {
        if (input.isEmpty()) {
            return input;
        }
        String out = OPENAI_KEY.matcher(input).replaceAll("sk-***REDACTED***");
        out = BEARER_TOKEN.matcher(out).replaceAll("Bearer ***REDACTED***");
        out = GENERIC_API_KEY.matcher(out).replaceAll("$1***REDACTED***");
        return out;
    }
}
