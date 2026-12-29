package com.yovo.lib_common.log.internal.async;

import androidx.annotation.NonNull;

import com.yovo.lib_common.log.model.LogLevel;
import com.yovo.lib_common.log.model.LogRecord;
import com.yovo.lib_common.log.model.LogSink;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Iterator;
import java.util.List;
import java.util.Set;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 有界队列 + 单写线程：批量 drain + 代际刷盘屏障；溢出优先丢弃 V/D 并累计丢弃数。
 */
public final class AsyncLogWriter {

    private static final long POLL_TIMEOUT_MS = 200L;
    private static final int BATCH_SIZE = 256;

    private final BlockingQueue<LogRecord> queue;
    private final List<LogSink> sinks;
    private final Set<LogLevel> urgentLevels;
    private final Thread writerThread;
    private final AtomicBoolean running = new AtomicBoolean(true);
    private final AtomicLong droppedCount = new AtomicLong(0L);
    private final Object flushLock = new Object();
    private long flushGeneration;
    private long flushedGeneration;

    public AsyncLogWriter(int capacity,
                          @NonNull Collection<LogSink> sinks,
                          @NonNull Set<LogLevel> urgentLevels) {
        this.queue = new LinkedBlockingQueue<>(Math.max(1, capacity));
        this.sinks = new ArrayList<>(sinks);
        this.urgentLevels = urgentLevels;
        writerThread = new Thread(this::loop, "YoLogWriter");
        writerThread.setDaemon(true);
        writerThread.start();
    }

    public void enqueue(@NonNull LogRecord record) {
        if (!running.get()) {
            return;
        }
        if (queue.offer(record)) {
            if (isUrgent(record)) {
                requestFlush();
            }
            return;
        }
        if (!dropFirst(candidate -> candidate.level() == LogLevel.VERBOSE
                || candidate.level() == LogLevel.DEBUG)) {
            if (!dropFirst(candidate -> candidate.level() != LogLevel.ERROR
                    && candidate.level() != LogLevel.ASSERT)) {
                if (isUrgent(record)) {
                    // 队列已满且都是紧急级别：丢最旧，保留当前紧急记录。
                    if (queue.poll() != null) {
                        droppedCount.incrementAndGet();
                    }
                } else {
                    droppedCount.incrementAndGet();
                    return;
                }
            } else {
                droppedCount.incrementAndGet();
            }
        } else {
            droppedCount.incrementAndGet();
        }
        if (queue.offer(record)) {
            if (isUrgent(record)) {
                requestFlush();
            }
        } else {
            droppedCount.incrementAndGet();
        }
    }

    public long droppedCount() {
        return droppedCount.get();
    }

    /** 通知写线程尽快刷盘（不等待）。 */
    public void requestFlush() {
        synchronized (flushLock) {
            flushGeneration++;
            flushLock.notifyAll();
        }
    }

    /** 代际屏障：等待在调用前已入队的全部记录写完并刷盘。 */
    public boolean flush(long timeoutMs) {
        long deadline = System.currentTimeMillis() + Math.max(0L, timeoutMs);
        synchronized (flushLock) {
            long target = ++flushGeneration;
            flushLock.notifyAll();
            long remaining;
            while (flushedGeneration < target
                    && (remaining = deadline - System.currentTimeMillis()) > 0) {
                try {
                    flushLock.wait(remaining);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    return flushedGeneration >= target;
                }
            }
            return flushedGeneration >= target;
        }
    }

    public void shutdown() {
        running.set(false);
        synchronized (flushLock) {
            flushGeneration++;
            flushLock.notifyAll();
        }
        try {
            writerThread.join(15_000L);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        for (LogSink sink : sinks) {
            try {
                sink.close();
            } catch (RuntimeException ignored) {
                // 单个 sink 关闭失败不得阻断其余 sink 释放。
            }
        }
    }

    private boolean isUrgent(@NonNull LogRecord record) {
        return urgentLevels.contains(record.level());
    }

    private boolean dropFirst(@NonNull java.util.function.Predicate<LogRecord> predicate) {
        Iterator<LogRecord> iterator = queue.iterator();
        while (iterator.hasNext()) {
            LogRecord candidate = iterator.next();
            if (predicate.test(candidate)) {
                iterator.remove();
                return true;
            }
        }
        return false;
    }

    private void loop() {
        List<LogRecord> batch = new ArrayList<>(BATCH_SIZE);
        while (running.get() || !queue.isEmpty()) {
            long targetGeneration;
            synchronized (flushLock) {
                targetGeneration = flushGeneration;
            }
            boolean wroteAny = false;
            int drained;
            do {
                batch.clear();
                drained = queue.drainTo(batch, BATCH_SIZE);
                if (drained > 0) {
                    wroteAny = true;
                    for (LogRecord record : batch) {
                        for (LogSink sink : sinks) {
                            try {
                                sink.write(record);
                            } catch (RuntimeException ignored) {
                                // 隔离单个异常 sink，保障日志写线程永不崩溃。
                            }
                        }
                    }
                }
            } while (drained > 0 && (targetGeneration > flushedGeneration || !running.get()));

            if (wroteAny || targetGeneration > flushedGeneration) {
                for (LogSink sink : sinks) {
                    try {
                        sink.flush();
                    } catch (RuntimeException ignored) {
                        // 隔离单个异常 sink。
                    }
                }
                synchronized (flushLock) {
                    if (targetGeneration > flushedGeneration) {
                        flushedGeneration = targetGeneration;
                        flushLock.notifyAll();
                    }
                }
            }
            if (!wroteAny && queue.isEmpty()) {
                synchronized (flushLock) {
                    if (flushGeneration == flushedGeneration && running.get()) {
                        try {
                            flushLock.wait(POLL_TIMEOUT_MS);
                        } catch (InterruptedException e) {
                            if (!running.get() && queue.isEmpty()) {
                                break;
                            }
                        }
                    }
                }
            }
        }
    }
}
