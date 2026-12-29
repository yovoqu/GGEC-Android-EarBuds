package com.yovo.lib_common.log.internal.sink;

import androidx.annotation.NonNull;

import com.yovo.lib_common.log.model.LogRecord;
import com.yovo.lib_common.log.model.LogSink;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;

/**
 * 有界内存环形日志缓冲：供崩溃转储、诊断包导出与实时排障面板快速快照，零磁盘 I/O。
 */
public final class RingBufferSink implements LogSink {

    private final Object lock = new Object();
    private final int capacity;
    private final Deque<LogRecord> ring;

    public RingBufferSink(int capacity) {
        this.capacity = Math.max(1, capacity);
        this.ring = new ArrayDeque<>(this.capacity);
    }

    @Override
    public void write(@NonNull LogRecord record) {
        synchronized (lock) {
            if (ring.size() >= capacity) {
                ring.pollFirst();
            }
            ring.addLast(record);
        }
    }

    @Override
    public void flush() {
        // 内存环形缓冲无需刷盘。
    }

    @Override
    public void close() {
        // 保留最近记录供关闭后诊断读取。
    }

    @NonNull
    public List<LogRecord> snapshot(int maxCount) {
        if (maxCount <= 0) {
            return List.of();
        }
        synchronized (lock) {
            List<LogRecord> all = new ArrayList<>(ring);
            if (all.size() <= maxCount) {
                return List.copyOf(all);
            }
            return List.copyOf(all.subList(all.size() - maxCount, all.size()));
        }
    }

    public int size() {
        synchronized (lock) {
            return ring.size();
        }
    }
}
