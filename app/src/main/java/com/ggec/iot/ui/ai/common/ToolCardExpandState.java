package com.ggec.iot.ui.ai.common;

import androidx.annotation.NonNull;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;

/**
 * 视图/适配器级工具步骤卡展开态存储（有界 LRU，严禁进程级 {@code static} 全局缓存）。
 *
 * <p>每个列表适配器或页面持有独立实例，随 Activity / View 销毁自然回收，
 * 确保不同页面或重启会话之间绝不发生展开状态串台。</p>
 */
public final class ToolCardExpandState {

    public static final int DEFAULT_MAX_ENTRIES = 128;

    private final Map<String, Boolean> states;

    public ToolCardExpandState() {
        this(DEFAULT_MAX_ENTRIES);
    }

    public ToolCardExpandState(int maxEntries) {
        if (maxEntries <= 0) {
            throw new IllegalArgumentException("maxEntries must be positive: " + maxEntries);
        }
        int limit = maxEntries;
        this.states = new LinkedHashMap<>(Math.min(32, limit), 0.75f, true) {
            @Override
            protected boolean removeEldestEntry(Map.Entry<String, Boolean> eldest) {
                return size() > limit;
            }
        };
    }

    public boolean isExpanded(@NonNull String cardKey) {
        Objects.requireNonNull(cardKey, "cardKey");
        return Boolean.TRUE.equals(states.get(cardKey));
    }

    public void setExpanded(@NonNull String cardKey, boolean expanded) {
        Objects.requireNonNull(cardKey, "cardKey");
        states.put(cardKey, expanded);
    }

    public boolean toggle(@NonNull String cardKey) {
        Objects.requireNonNull(cardKey, "cardKey");
        boolean next = !isExpanded(cardKey);
        states.put(cardKey, next);
        return next;
    }

    public void clear() {
        states.clear();
    }

    public int size() {
        return states.size();
    }
}
