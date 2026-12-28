package com.yovo.biz_agent.model.workflow;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** 包内工具：保留 null 值与插入顺序的深拷贝不可变集合构建器。 */
final class WorkflowStateCollections {

    private WorkflowStateCollections() {
    }

    @NonNull
    static Map<String, Object> deepUnmodifiableMap(@NonNull Map<String, Object> source) {
        Map<String, Object> copy = new LinkedHashMap<>(source.size());
        for (Map.Entry<String, Object> entry : source.entrySet()) {
            copy.put(entry.getKey(), deepCopyValue(entry.getValue()));
        }
        return Collections.unmodifiableMap(copy);
    }

    @Nullable
    @SuppressWarnings("unchecked")
    static Object deepCopyValue(@Nullable Object value) {
        if (value == null) {
            return null;
        }
        if (value instanceof Map<?, ?> rawMap) {
            Map<String, Object> copy = new LinkedHashMap<>(rawMap.size());
            for (Map.Entry<?, ?> entry : rawMap.entrySet()) {
                if (entry.getKey() == null) {
                    throw new IllegalArgumentException("Workflow state map keys must not be null");
                }
                copy.put(String.valueOf(entry.getKey()), deepCopyValue(entry.getValue()));
            }
            return Collections.unmodifiableMap(copy);
        }
        if (value instanceof List<?> rawList) {
            List<Object> copy = new ArrayList<>(rawList.size());
            for (Object item : rawList) {
                copy.add(deepCopyValue(item));
            }
            return Collections.unmodifiableList(copy);
        }
        return value;
    }
}
