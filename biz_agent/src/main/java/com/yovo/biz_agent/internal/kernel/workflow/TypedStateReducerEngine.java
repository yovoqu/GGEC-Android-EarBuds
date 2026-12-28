package com.yovo.biz_agent.internal.kernel.workflow;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.yovo.biz_agent.spi.StateReducer;
import com.yovo.biz_agent.spi.WorkflowDefinition;
import com.yovo.biz_agent.spi.WorkflowNode;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * 确定性不可变状态归约引擎：
 * 绝不原地修改共享状态 Map；按声明顺序将单节点或多个并行分支输出的 {@link WorkflowNode.StatePatch}
 * 依次通过图注册的 {@link StateReducer} 归约出不可变状态快照。
 */
public final class TypedStateReducerEngine {

    @NonNull
    public Map<String, Object> applyPatch(
            @NonNull Map<String, Object> baseState,
            @NonNull WorkflowNode.StatePatch patch,
            @NonNull WorkflowDefinition graph) {
        Objects.requireNonNull(baseState, "baseState");
        Objects.requireNonNull(patch, "patch");
        Objects.requireNonNull(graph, "graph");
        if (patch.isEmpty()) {
            return deepImmutableMap(baseState);
        }
        return applyPatches(baseState, List.of(patch), graph);
    }

    @NonNull
    public Map<String, Object> applyPatches(
            @NonNull Map<String, Object> baseState,
            @NonNull List<WorkflowNode.StatePatch> orderedPatches,
            @NonNull WorkflowDefinition graph) {
        Objects.requireNonNull(baseState, "baseState");
        Objects.requireNonNull(orderedPatches, "orderedPatches");
        Objects.requireNonNull(graph, "graph");

        Map<String, Object> next = new LinkedHashMap<>(baseState.size());
        for (Map.Entry<String, Object> entry : baseState.entrySet()) {
            next.put(entry.getKey(), deepImmutableValue(entry.getValue()));
        }

        for (WorkflowNode.StatePatch patch : orderedPatches) {
            if (patch.isEmpty()) {
                continue;
            }
            for (Map.Entry<String, Object> update : patch.updates().entrySet()) {
                String key = update.getKey();
                Object currentValue = next.get(key);
                Object incomingValue = deepImmutableValue(update.getValue());
                StateReducer reducer = graph.reducerFor(key);
                Object reduced = reducer.reduce(currentValue, incomingValue);
                next.put(key, deepImmutableValue(reduced));
            }
        }
        return Collections.unmodifiableMap(next);
    }

    @NonNull
    public Map<String, Object> deepImmutableMap(@NonNull Map<String, Object> source) {
        Map<String, Object> copy = new LinkedHashMap<>(source.size());
        for (Map.Entry<String, Object> entry : source.entrySet()) {
            copy.put(entry.getKey(), deepImmutableValue(entry.getValue()));
        }
        return Collections.unmodifiableMap(copy);
    }

    @Nullable
    private static Object deepImmutableValue(@Nullable Object value) {
        if (value == null) {
            return null;
        }
        if (value instanceof Map<?, ?> rawMap) {
            Map<String, Object> copy = new LinkedHashMap<>(rawMap.size());
            for (Map.Entry<?, ?> entry : rawMap.entrySet()) {
                if (entry.getKey() == null) {
                    throw new IllegalArgumentException("State map key must not be null");
                }
                copy.put(String.valueOf(entry.getKey()), deepImmutableValue(entry.getValue()));
            }
            return Collections.unmodifiableMap(copy);
        }
        if (value instanceof List<?> rawList) {
            List<Object> copy = new ArrayList<>(rawList.size());
            for (Object item : rawList) {
                copy.add(deepImmutableValue(item));
            }
            return Collections.unmodifiableList(copy);
        }
        return value;
    }
}
