package com.yovo.biz_agent.internal.kernel.memory;

import androidx.annotation.NonNull;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 强结构化 YAML Frontmatter + Markdown 编解码器（纯 Java，零三方 YAML 依赖）。
 * 兼顾人类在 Obsidian/编辑器中直接阅读修改与机器严格解析。
 */
public final class MarkdownFrontmatterCodec {

    public record Document(@NonNull Map<String, String> frontmatter, @NonNull String body) {
    }

    private MarkdownFrontmatterCodec() {
    }

    @NonNull
    public static String encode(@NonNull Map<String, String> frontmatter, @NonNull String body) {
        StringBuilder sb = new StringBuilder();
        sb.append("---\n");
        for (Map.Entry<String, String> entry : frontmatter.entrySet()) {
            if (entry.getValue() == null) {
                continue;
            }
            sb.append(entry.getKey()).append(": ").append(escapeScalar(entry.getValue())).append('\n');
        }
        sb.append("---\n\n");
        sb.append(body.trim()).append('\n');
        return sb.toString();
    }

    @NonNull
    public static Document decode(@NonNull String markdown) {
        Map<String, String> meta = new LinkedHashMap<>();
        String normalized = markdown.replace("\r\n", "\n");
        if (!normalized.startsWith("---\n")) {
            return new Document(meta, normalized.trim());
        }
        int endIdx = normalized.indexOf("\n---\n", 4);
        if (endIdx < 0) {
            return new Document(meta, normalized.trim());
        }
        String header = normalized.substring(4, endIdx);
        for (String line : header.split("\n")) {
            int colon = line.indexOf(':');
            if (colon <= 0) {
                continue;
            }
            String key = line.substring(0, colon).trim();
            String value = unescapeScalar(line.substring(colon + 1).trim());
            meta.put(key, value);
        }
        String body = normalized.substring(endIdx + 5).trim();
        return new Document(meta, body);
    }

    @NonNull
    public static String encodeList(@NonNull List<String> items) {
        if (items.isEmpty()) {
            return "[]";
        }
        StringBuilder sb = new StringBuilder("[");
        for (int i = 0; i < items.size(); i++) {
            if (i > 0) {
                sb.append(", ");
            }
            sb.append(items.get(i).replace(",", " ").replace("]", "").replace("[", "").trim());
        }
        sb.append(']');
        return sb.toString();
    }

    @NonNull
    public static List<String> decodeList(@NonNull String raw) {
        String trimmed = raw.trim();
        if (trimmed.startsWith("[") && trimmed.endsWith("]")) {
            trimmed = trimmed.substring(1, trimmed.length() - 1).trim();
        }
        if (trimmed.isEmpty()) {
            return List.of();
        }
        List<String> out = new ArrayList<>();
        for (String token : trimmed.split(",")) {
            String clean = token.trim();
            if (!clean.isEmpty()) {
                out.add(clean);
            }
        }
        return List.copyOf(out);
    }

    private static String escapeScalar(String value) {
        String clean = value.replace("\r", " ").replace("\n", " ");
        if (clean.contains(":") || clean.startsWith("\"") || clean.startsWith("'")) {
            return "\"" + clean.replace("\"", "\\\"") + "\"";
        }
        return clean;
    }

    private static String unescapeScalar(String value) {
        if (value.length() >= 2 && value.startsWith("\"") && value.endsWith("\"")) {
            return value.substring(1, value.length() - 1).replace("\\\"", "\"");
        }
        return value;
    }
}
