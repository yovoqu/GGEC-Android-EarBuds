package com.yovo.biz_agent.internal.port;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.yovo.biz_agent.model.tool.ToolSpec;

import org.json.JSONException;
import org.json.JSONObject;

import java.util.Iterator;

/**
 * 工具调用轨迹摘要与展示名提取器（纯 Java、设备无关、归属端口层供快慢脑内核共享）：
 * 从规范化命名空间工具名中提取可读短名，并从结构化 JSON 输出中提炼紧凑单行摘要。
 */
public final class ToolTraceSummarizer {

    private static final int MAX_SUMMARY_LENGTH = 160;

    private ToolTraceSummarizer() {
    }

    /** 解析人类可读的工具短名（自动剥离 {@code ep__<owner>__} / {@code mcp__<server>__} 前缀）。 */
    @NonNull
    public static String resolveDisplayName(
            @NonNull String exposedToolName,
            @Nullable ToolPort.ToolSourceMapping sourceMapping,
            @Nullable ToolSpec spec) {
        if (sourceMapping != null && !sourceMapping.originalToolName().isBlank()) {
            return sourceMapping.originalToolName().trim();
        }
        String name = spec != null ? spec.name() : exposedToolName;
        int sep = name.lastIndexOf("__");
        if (sep >= 0 && sep + 2 < name.length()) {
            return name.substring(sep + 2);
        }
        return name;
    }

    /** 从工具 JSON 结果中提炼简洁可读摘要，优先抽取语义字段，避免直接裸露大段原始 JSON。 */
    @Nullable
    public static String summarizeResult(@Nullable String resultJson, boolean isError) {
        if (resultJson == null || resultJson.isBlank()) {
            return null;
        }
        String trimmed = resultJson.trim();
        if (!trimmed.startsWith("{")) {
            return clamp(trimmed);
        }
        try {
            JSONObject obj = new JSONObject(trimmed);
            if (isError) {
                String msg = firstNonBlank(obj, "message", "error", "reason", "detail");
                return msg != null ? clamp(msg) : clamp(trimmed);
            }
            String explicit = firstNonBlank(obj, "summary", "message", "note", "status");
            if (explicit != null && obj.length() <= 4) {
                return clamp(explicit);
            }
            StringBuilder sb = new StringBuilder();
            Iterator<String> keys = obj.keys();
            int shown = 0;
            while (keys.hasNext() && shown < 4) {
                String key = keys.next();
                if ("ok".equals(key) || "operation".equals(key) || "deviceType".equals(key)
                        || "capturedAtMs".equals(key)) {
                    continue;
                }
                if (obj.isNull(key)) {
                    continue;
                }
                Object val = obj.opt(key);
                if (val == null) {
                    continue;
                }
                String valStr = String.valueOf(val).trim();
                if (valStr.isEmpty() || valStr.startsWith("{") || valStr.startsWith("[")) {
                    continue;
                }
                if (sb.length() > 0) {
                    sb.append(" · ");
                }
                sb.append(key).append('=').append(valStr);
                shown++;
            }
            if (sb.length() > 0) {
                return clamp(sb.toString());
            }
            return explicit != null ? clamp(explicit) : null;
        } catch (JSONException ignored) {
            return clamp(trimmed);
        }
    }

    @Nullable
    private static String firstNonBlank(@NonNull JSONObject obj, @NonNull String... keys) {
        for (String key : keys) {
            if (!obj.isNull(key)) {
                String v = obj.optString(key, "").trim();
                if (!v.isEmpty()) {
                    return v;
                }
            }
        }
        return null;
    }

    @NonNull
    private static String clamp(@NonNull String raw) {
        String singleLine = raw.replace('\r', ' ').replace('\n', ' ').trim();
        if (singleLine.length() <= MAX_SUMMARY_LENGTH) {
            return singleLine;
        }
        return singleLine.substring(0, MAX_SUMMARY_LENGTH - 1).trim() + "…";
    }
}
