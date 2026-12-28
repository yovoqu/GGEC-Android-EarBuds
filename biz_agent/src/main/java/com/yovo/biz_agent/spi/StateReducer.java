package com.yovo.biz_agent.spi;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 确定性状态归约器（State Reducer）：用于将节点或并行分支输出的不可变 {@code StatePatch}
 * 安全合并到全局状态树，彻底消除并行分支并发写覆盖。
 */
@FunctionalInterface
public interface StateReducer {

    @Nullable
    Object reduce(@Nullable Object currentValue, @Nullable Object incomingValue);

    /** 默认策略：后者覆盖前者（Last-Write-Wins）。 */
    @NonNull
    static StateReducer lastWriteWins() {
        return (current, incoming) -> incoming;
    }

    /** 不可变列表追加归约：保留已有元素并顺序追加新列表/新元素，永不原地修改输入。 */
    @NonNull
    static StateReducer listAppend() {
        return (current, incoming) -> {
            List<Object> merged = new ArrayList<>();
            if (current instanceof List<?> currentList) {
                merged.addAll(currentList);
            } else if (current != null) {
                merged.add(current);
            }
            if (incoming instanceof List<?> incomingList) {
                merged.addAll(incomingList);
            } else if (incoming != null) {
                merged.add(incoming);
            }
            return Collections.unmodifiableList(merged);
        };
    }

    /** 不可变映射递归合并归约：保留插入顺序，同名嵌套 Map 递归合并，其余由 incoming 覆盖。 */
    @NonNull
    static StateReducer mapMerge() {
        return StateReducer::mergeMaps;
    }

    /** 数值累加归约：全整数输入返回 Long，含浮点输入返回 Double。 */
    @NonNull
    static StateReducer numericSum() {
        return (current, incoming) -> {
            if (current == null) {
                return incoming;
            }
            if (incoming == null) {
                return current;
            }
            if (!(current instanceof Number left) || !(incoming instanceof Number right)) {
                throw new IllegalArgumentException(
                        "numericSum reducer expects Number values, got "
                                + current.getClass().getSimpleName() + " and "
                                + incoming.getClass().getSimpleName());
            }
            boolean floating = (left instanceof Double) || (left instanceof Float)
                    || (right instanceof Double) || (right instanceof Float);
            if (floating) {
                return left.doubleValue() + right.doubleValue();
            }
            return left.longValue() + right.longValue();
        };
    }

    @Nullable
    private static Object mergeMaps(@Nullable Object current, @Nullable Object incoming) {
        if (incoming == null) {
            return current;
        }
        if (!(incoming instanceof Map<?, ?> incomingMap)) {
            return incoming;
        }
        Map<String, Object> merged = new LinkedHashMap<>();
        if (current instanceof Map<?, ?> currentMap) {
            for (Map.Entry<?, ?> entry : currentMap.entrySet()) {
                merged.put(String.valueOf(entry.getKey()), entry.getValue());
            }
        }
        for (Map.Entry<?, ?> entry : incomingMap.entrySet()) {
            String key = String.valueOf(entry.getKey());
            Object incVal = entry.getValue();
            Object curVal = merged.get(key);
            if (curVal instanceof Map<?, ?> && incVal instanceof Map<?, ?>) {
                merged.put(key, mergeMaps(curVal, incVal));
            } else {
                merged.put(key, incVal);
            }
        }
        return Collections.unmodifiableMap(merged);
    }
}
