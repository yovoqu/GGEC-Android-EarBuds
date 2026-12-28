package com.yovo.biz_agent.spi;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.yovo.biz_agent.model.workflow.NodeRetryPolicy;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;

/**
 * Superstep 状态图工作流节点 SPI：
 * 节点返回不可变 {@link StatePatch} 或调用 {@link WorkflowExecutionContext#interrupt(String, String)} 挂起；
 * 可选声明节点级 {@link NodeRetryPolicy} 与 Saga {@link CompensationHandler}。
 */
@FunctionalInterface
public interface WorkflowNode {

    @NonNull
    StatePatch execute(@NonNull WorkflowExecutionContext context) throws Exception;

    @NonNull
    default NodeRetryPolicy retryPolicy() {
        return NodeRetryPolicy.NO_RETRY;
    }

    @Nullable
    default CompensationHandler compensationHandler() {
        return null;
    }

    @NonNull
    static WorkflowNode withOptions(
            @NonNull WorkflowNode delegate,
            @Nullable NodeRetryPolicy retryPolicy,
            @Nullable CompensationHandler compensationHandler) {
        Objects.requireNonNull(delegate, "delegate");
        NodeRetryPolicy effectivePolicy = retryPolicy != null ? retryPolicy : delegate.retryPolicy();
        CompensationHandler effectiveCompensation =
                compensationHandler != null ? compensationHandler : delegate.compensationHandler();
        return new WorkflowNode() {
            @NonNull
            @Override
            public StatePatch execute(@NonNull WorkflowExecutionContext context) throws Exception {
                return delegate.execute(context);
            }

            @NonNull
            @Override
            public NodeRetryPolicy retryPolicy() {
                return effectivePolicy;
            }

            @Nullable
            @Override
            public CompensationHandler compensationHandler() {
                return effectiveCompensation;
            }
        };
    }

    /** Saga 补偿处理器：下游发生不可恢复失败时按成功节点的逆序调用。 */
    @FunctionalInterface
    interface CompensationHandler {
        void compensate(
                @NonNull WorkflowExecutionContext context,
                @NonNull Map<String, Object> recordedPatch) throws Exception;
    }

    /** 节点输出的不可变状态增量补丁（允许显式写入 null 值，保留键插入顺序）。 */
    final class StatePatch {

        private static final StatePatch EMPTY = new StatePatch(Map.of());

        private final Map<String, Object> updates;

        private StatePatch(@NonNull Map<String, Object> updates) {
            Map<String, Object> copy = new LinkedHashMap<>(updates.size());
            for (Map.Entry<String, Object> entry : updates.entrySet()) {
                String key = Objects.requireNonNull(entry.getKey(), "StatePatch key must not be null");
                copy.put(key, entry.getValue());
            }
            this.updates = Collections.unmodifiableMap(copy);
        }

        @NonNull
        public static StatePatch empty() {
            return EMPTY;
        }

        @NonNull
        public static StatePatch of(@NonNull String key, @Nullable Object value) {
            Map<String, Object> map = new LinkedHashMap<>(1);
            map.put(Objects.requireNonNull(key, "key"), value);
            return new StatePatch(map);
        }

        @NonNull
        public static StatePatch of(@NonNull Map<String, Object> updates) {
            Objects.requireNonNull(updates, "updates");
            if (updates.isEmpty()) {
                return EMPTY;
            }
            return new StatePatch(updates);
        }

        @NonNull
        public static Builder builder() {
            return new Builder();
        }

        @NonNull
        public Map<String, Object> updates() {
            return updates;
        }

        public boolean isEmpty() {
            return updates.isEmpty();
        }

        @Override
        public boolean equals(Object o) {
            if (this == o) {
                return true;
            }
            if (!(o instanceof StatePatch other)) {
                return false;
            }
            return updates.equals(other.updates);
        }

        @Override
        public int hashCode() {
            return updates.hashCode();
        }

        @Override
        public String toString() {
            return "StatePatch" + updates;
        }

        public static final class Builder {
            private final Map<String, Object> map = new LinkedHashMap<>();

            @NonNull
            public Builder put(@NonNull String key, @Nullable Object value) {
                map.put(Objects.requireNonNull(key, "key"), value);
                return this;
            }

            @NonNull
            public Builder putAll(@NonNull Map<String, Object> values) {
                Objects.requireNonNull(values, "values");
                for (Map.Entry<String, Object> entry : values.entrySet()) {
                    put(entry.getKey(), entry.getValue());
                }
                return this;
            }

            @NonNull
            public StatePatch build() {
                return StatePatch.of(map);
            }
        }
    }
}
