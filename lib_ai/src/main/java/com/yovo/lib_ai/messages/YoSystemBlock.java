package com.yovo.lib_ai.messages;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import org.json.JSONException;
import org.json.JSONObject;

import java.util.Objects;

/**
 * Anthropic Messages 多块 System Prompt 里的单个文本块，支持块级精准 {@code cache_control} 断点。
 *
 * <p>典型用法：静态区（Zone A）末尾与会话稳定区（Zone B）检查点各挂一个
 * {@code {"type":"ephemeral"}}，动态区（Zone C）不挂缓存标记，避免缓存击穿。</p>
 */
public final class YoSystemBlock {

    private final String text;
    @Nullable
    private final JSONObject cacheControl;

    public YoSystemBlock(@NonNull String text, @Nullable JSONObject cacheControl) {
        this.text = Objects.requireNonNull(text, "text");
        this.cacheControl = cacheControl == null ? null : copy(cacheControl);
    }

    @NonNull
    public static YoSystemBlock of(@NonNull String text) {
        return new YoSystemBlock(text, null);
    }

    @NonNull
    public static YoSystemBlock of(@NonNull String text, @Nullable JSONObject cacheControl) {
        return new YoSystemBlock(text, cacheControl);
    }

    /**
     * 构造带 {@code {"type": "ephemeral"}} 缓存断点的 System 文本块。
     */
    @NonNull
    public static YoSystemBlock ephemeral(@NonNull String text) {
        try {
            return new YoSystemBlock(text, new JSONObject().put("type", "ephemeral"));
        } catch (JSONException exception) {
            throw new IllegalStateException("Failed to build ephemeral cache_control", exception);
        }
    }

    @NonNull
    public String text() {
        return text;
    }

    @Nullable
    public JSONObject cacheControl() {
        return cacheControl == null ? null : copy(cacheControl);
    }

    @NonNull
    public YoSystemBlock withCacheControl(@Nullable JSONObject cacheControl) {
        return new YoSystemBlock(text, cacheControl);
    }

    @Override
    public boolean equals(Object other) {
        if (this == other) {
            return true;
        }
        if (!(other instanceof YoSystemBlock that)) {
            return false;
        }
        String leftCache = cacheControl == null ? null : cacheControl.toString();
        String rightCache = that.cacheControl == null ? null : that.cacheControl.toString();
        return text.equals(that.text) && Objects.equals(leftCache, rightCache);
    }

    @Override
    public int hashCode() {
        return Objects.hash(text, cacheControl == null ? null : cacheControl.toString());
    }

    @NonNull
    @Override
    public String toString() {
        return "YoSystemBlock{textLength=" + text.length()
                + ", cached=" + (cacheControl != null) + '}';
    }

    private static JSONObject copy(JSONObject json) {
        try {
            return new JSONObject(json.toString());
        } catch (JSONException exception) {
            throw new IllegalArgumentException("Invalid JSON object", exception);
        }
    }
}
