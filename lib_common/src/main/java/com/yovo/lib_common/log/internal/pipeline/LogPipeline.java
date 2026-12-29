package com.yovo.lib_common.log.internal.pipeline;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.yovo.lib_common.log.internal.async.AsyncLogWriter;
import com.yovo.lib_common.log.internal.sink.FileSink;
import com.yovo.lib_common.log.internal.sink.LogcatSink;
import com.yovo.lib_common.log.internal.sink.RingBufferSink;
import com.yovo.lib_common.log.model.FileLogReason;
import com.yovo.lib_common.log.model.FileLogStatus;
import com.yovo.lib_common.log.model.LogConfig;
import com.yovo.lib_common.log.model.LogInterceptor;
import com.yovo.lib_common.log.model.LogRecord;
import com.yovo.lib_common.log.model.LogSink;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * 日志流水线：Interceptor → RingBuffer → Logcat（同步）→ 实时订阅者（异常隔离）→ 有界队列（异步 File/Extra）。
 */
public final class LogPipeline {

    @NonNull
    private final LogConfig config;

    @NonNull
    private final RingBufferSink ringBufferSink;

    @Nullable
    private final LogcatSink logcatSink;

    @Nullable
    private final FileSink fileSink;

    @Nullable
    private final FileLogStatus fallbackStatus;

    @Nullable
    private final AsyncLogWriter writer;

    @NonNull
    private final List<LogInterceptor> interceptors;

    @NonNull
    private final CopyOnWriteArrayList<LogSink> subscribers;

    public LogPipeline(@NonNull LogConfig config,
                       @NonNull RingBufferSink ringBufferSink,
                       @Nullable LogcatSink logcatSink,
                       @Nullable FileSink fileSink,
                       @Nullable AsyncLogWriter writer,
                       @Nullable FileLogStatus fallbackStatus,
                       @NonNull List<LogInterceptor> interceptors,
                       @NonNull CopyOnWriteArrayList<LogSink> subscribers) {
        this.config = config;
        this.ringBufferSink = ringBufferSink;
        this.logcatSink = logcatSink;
        this.fileSink = fileSink;
        this.writer = writer;
        this.fallbackStatus = fallbackStatus;
        this.interceptors = new ArrayList<>(interceptors);
        this.subscribers = subscribers;
    }

    /**
     * @return 是否通过拦截器并完成派发。
     */
    public boolean log(@NonNull LogRecord record) {
        LogRecord current = record;
        for (LogInterceptor interceptor : interceptors) {
            current = interceptor.intercept(current);
            if (current == null) {
                return false;
            }
        }
        ringBufferSink.write(current);
        if (logcatSink != null) {
            logcatSink.write(current);
        }
        for (LogSink subscriber : subscribers) {
            try {
                subscriber.write(current);
            } catch (RuntimeException ignored) {
                // 隔离订阅者异常，不得破坏日志总线主链路。
            }
        }
        if (writer != null) {
            writer.enqueue(current);
        }
        return true;
    }

    @NonNull
    public List<LogRecord> recentRecords(int maxCount) {
        return ringBufferSink.snapshot(maxCount);
    }

    public long droppedCount() {
        return writer != null ? writer.droppedCount() : 0L;
    }

    @NonNull
    public FileLogStatus fileStatus() {
        return fileSink != null
                ? fileSink.status()
                : fallbackStatus != null
                ? fallbackStatus
                : FileLogStatus.disabled(FileLogReason.NOT_REQUESTED, "file sink not installed");
    }

    public void flush(long timeoutMs) {
        if (writer != null) {
            writer.flush(timeoutMs);
        } else if (fileSink != null) {
            fileSink.flush();
        }
    }

    public void shutdown() {
        if (writer != null) {
            writer.shutdown();
        } else if (fileSink != null) {
            fileSink.close();
        }
    }
}
