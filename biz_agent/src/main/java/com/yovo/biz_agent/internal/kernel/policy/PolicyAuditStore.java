package com.yovo.biz_agent.internal.kernel.policy;

import androidx.annotation.NonNull;

import com.yovo.biz_agent.model.policy.PolicyAuditRecord;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.List;
import java.util.Objects;

/**
 * 有界线程安全策略审计环形缓冲区（默认保留最近 512 条审计记录）。
 */
public final class PolicyAuditStore {

    public static final int DEFAULT_CAPACITY = 512;

    private final int capacity;
    private final Deque<PolicyAuditRecord> records;

    public PolicyAuditStore() {
        this(DEFAULT_CAPACITY);
    }

    public PolicyAuditStore(int capacity) {
        this.capacity = Math.max(1, capacity);
        this.records = new ArrayDeque<>(this.capacity);
    }

    public synchronized void record(@NonNull PolicyAuditRecord entry) {
        Objects.requireNonNull(entry, "entry");
        if (records.size() >= capacity) {
            records.removeFirst();
        }
        records.addLast(entry);
    }

    @NonNull
    public synchronized List<PolicyAuditRecord> snapshot() {
        return List.copyOf(records);
    }

    public synchronized int size() {
        return records.size();
    }

    public synchronized void clear() {
        records.clear();
    }
}
