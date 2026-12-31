package com.yovo.biz_agent.internal.port;

import androidx.annotation.NonNull;

import com.yovo.biz_agent.model.tool.ToolError;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.Objects;

/**
 * 统一标准 LLM 工具失败信封编码器（纯 Java、归属端口层供 ToolEngine / ReasoningLoop / Realtime 共享）：
 * 始终输出 {@code {"ok":false,"error":{"code","category","retryable","message","recoveryGuidance"?,"details"?}}}。
 */
public final class ToolErrorJson {

    private ToolErrorJson() {
    }

    @NonNull
    public static String encode(@NonNull ToolError error) {
        Objects.requireNonNull(error, "error");
        try {
            JSONObject errObj = new JSONObject()
                    .put("code", error.code())
                    .put("category", error.category().name())
                    .put("retryable", error.retryable())
                    .put("message", error.message());
            if (error.recoveryGuidance() != null && !error.recoveryGuidance().isBlank()) {
                errObj.put("recoveryGuidance", error.recoveryGuidance());
            }
            if (error.detailsJson() != null && !error.detailsJson().isBlank()) {
                String trimmed = error.detailsJson().trim();
                if (trimmed.startsWith("{")) {
                    try {
                        errObj.put("details", new JSONObject(trimmed));
                    } catch (JSONException ignored) {
                        errObj.put("details", trimmed);
                    }
                } else if (trimmed.startsWith("[")) {
                    try {
                        errObj.put("details", new JSONArray(trimmed));
                    } catch (JSONException ignored) {
                        errObj.put("details", trimmed);
                    }
                } else {
                    errObj.put("details", trimmed);
                }
            }
            return new JSONObject()
                    .put("ok", false)
                    .put("error", errObj)
                    .toString();
        } catch (JSONException ignored) {
            return "{\"ok\":false,\"error\":{\"code\":\"TOOL_ERROR\",\"category\":\"INTERNAL\","
                    + "\"retryable\":false,\"message\":\"Tool execution failed\"}}";
        }
    }
}
