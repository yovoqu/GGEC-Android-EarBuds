package com.yovo.lib_common.fault.internal;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.yovo.lib_common.fault.model.FaultBreadcrumb;
import com.yovo.lib_common.fault.model.FaultDomain;
import com.yovo.lib_common.fault.model.FaultEvent;
import com.yovo.lib_common.fault.model.FaultHandling;
import com.yovo.lib_common.fault.model.FaultMetrics;
import com.yovo.lib_common.fault.model.FaultSeverity;
import com.yovo.lib_common.fault.model.FaultSubscriber;
import com.yovo.lib_common.log.YoLog;
import com.yovo.lib_common.log.model.LogLevel;
import com.yovo.lib_common.log.model.LogRecord;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.LongSupplier;

/**
 * 统一异常总线核心：
 * <ul>
 *   <li>有界故障环形缓冲（256）+ 面包屑环形缓冲（128）；</li>
 *   <li>突发同源去重节流（默认 1s 窗口，FATAL 与 USER_NOTIFY 永不抑制）；</li>
 *   <li>按域与按码聚合统计；</li>
 *   <li>自动写入 {@link YoLog} 并向订阅者做异常隔离派发。</li>
 * </ul>
 */
public final class FaultBusCore {

    public static final int DEFAULT_FAULT_CAPACITY = 256;
    public static final int DEFAULT_BREADCRUMB_CAPACITY = 128;
    public static final long DEFAULT_DEDUP_WINDOW_MS = 1_000L;
    private static final int MAX_CODE_BUCKETS = 256;
    private static final int MAX_DEDUP_KEYS = 256;
    private static final String LOG_TAG = "YoFaultBus";

    private static final class DedupSlot {
        long lastEmitMs;
        int suppressed;
    }

    private final Object lock = new Object();
    private final int faultCapacity;
    private final int breadcrumbCapacity;
    private final long dedupWindowMs;
    private final LongSupplier clockMs;
    private final boolean mirrorToLog;

    private final Deque<FaultEvent> recentFaults;
    private final Deque<FaultBreadcrumb> recentBreadcrumbs;
    private final Map<FaultDomain, Long> countsByDomain = new EnumMap<>(FaultDomain.class);
    private final LinkedHashMap<String, Long> countsByCode = new LinkedHashMap<>();
    private final LinkedHashMap<String, DedupSlot> dedupSlots = new LinkedHashMap<>();
    private final CopyOnWriteArrayList<FaultSubscriber> subscribers = new CopyOnWriteArrayList<>();
    private final AtomicLong seq = new AtomicLong(1L);
    private final AtomicLong totalPublished = new AtomicLong(0L);
    private final AtomicLong totalSuppressed = new AtomicLong(0L);

    public FaultBusCore() {
        this(DEFAULT_FAULT_CAPACITY, DEFAULT_BREADCRUMB_CAPACITY, DEFAULT_DEDUP_WINDOW_MS,
                System::currentTimeMillis, true);
    }

    public FaultBusCore(
            int faultCapacity,
            int breadcrumbCapacity,
            long dedupWindowMs,
            @NonNull LongSupplier clockMs,
            boolean mirrorToLog) {
        this.faultCapacity = Math.max(1, faultCapacity);
        this.breadcrumbCapacity = Math.max(1, breadcrumbCapacity);
        this.dedupWindowMs = Math.max(0L, dedupWindowMs);
        this.clockMs = Objects.requireNonNull(clockMs, "clockMs");
        this.mirrorToLog = mirrorToLog;
        this.recentFaults = new ArrayDeque<>(this.faultCapacity);
        this.recentBreadcrumbs = new ArrayDeque<>(this.breadcrumbCapacity);
    }

    public void subscribe(@NonNull FaultSubscriber subscriber) {
        Objects.requireNonNull(subscriber, "subscriber");
        subscribers.addIfAbsent(subscriber);
    }

    public void unsubscribe(@NonNull FaultSubscriber subscriber) {
        subscribers.remove(subscriber);
    }

    @NonNull
    public FaultEvent publish(
            @NonNull FaultSeverity severity,
            @NonNull FaultDomain domain,
            @NonNull FaultHandling handling,
            @NonNull String code,
            @NonNull String source,
            @NonNull String message,
            boolean retryable,
            @Nullable String traceId,
            @Nullable String sessionId,
            @Nullable String deviceId,
            @Nullable Map<String, String> attributes,
            @Nullable Throwable cause) {
        long now = clockMs.getAsLong();
        String id = "F-" + seq.getAndIncrement();
        FaultEvent event = new FaultEvent(
                now, id, severity, domain, handling, code, source, message,
                retryable, traceId, sessionId, deviceId, 0, attributes, cause);
        return publishInternal(event);
    }

    @NonNull
    public FaultEvent publishInternal(@NonNull FaultEvent event) {
        Objects.requireNonNull(event, "event");
        boolean emit = true;
        int carriedSuppressed = 0;

        synchronized (lock) {
            totalPublished.incrementAndGet();
            long prevDomain = countsByDomain.getOrDefault(event.domain(), 0L);
            countsByDomain.put(event.domain(), prevDomain + 1L);
            String codeKey = event.domain().name() + ":" + event.code();
            if (!countsByCode.containsKey(codeKey) && countsByCode.size() >= MAX_CODE_BUCKETS) {
                String oldest = countsByCode.keySet().iterator().next();
                countsByCode.remove(oldest);
            }
            countsByCode.put(codeKey, countsByCode.getOrDefault(codeKey, 0L) + 1L);

            boolean exempt = event.severity() == FaultSeverity.FATAL
                    || event.handling() == FaultHandling.USER_NOTIFY
                    || "WORKER_UNCAUGHT".equals(event.code())
                    || dedupWindowMs <= 0L;
            if (!exempt) {
                String dedupKey = codeKey + "@" + event.source();
                DedupSlot slot = dedupSlots.get(dedupKey);
                if (slot == null) {
                    if (dedupSlots.size() >= MAX_DEDUP_KEYS) {
                        String oldest = dedupSlots.keySet().iterator().next();
                        dedupSlots.remove(oldest);
                    }
                    slot = new DedupSlot();
                    slot.lastEmitMs = event.timestampMs();
                    dedupSlots.put(dedupKey, slot);
                } else if (event.timestampMs() >= slot.lastEmitMs
                        && (event.timestampMs() - slot.lastEmitMs) < dedupWindowMs) {
                    slot.suppressed++;
                    totalSuppressed.incrementAndGet();
                    emit = false;
                } else {
                    carriedSuppressed = slot.suppressed;
                    slot.suppressed = 0;
                    slot.lastEmitMs = event.timestampMs();
                }
            }

            if (emit) {
                FaultEvent recorded = carriedSuppressed > 0
                        ? event.withSuppressedCount(carriedSuppressed)
                        : event;
                if (recentFaults.size() >= faultCapacity) {
                    recentFaults.pollFirst();
                }
                recentFaults.addLast(recorded);
                event = recorded;
            }
        }

        if (!emit) {
            return event;
        }

        if (mirrorToLog) {
            LogLevel level = toLogLevel(event.severity());
            Map<String, String> fields = new HashMap<>();
            fields.put("faultId", event.faultId());
            fields.put("domain", event.domain().name());
            fields.put("handling", event.handling().name());
            fields.put("retryable", String.valueOf(event.retryable()));
            if (event.suppressedCount() > 0) {
                fields.put("suppressed", String.valueOf(event.suppressedCount()));
            }
            if (event.traceId() != null && !event.traceId().isEmpty()) {
                fields.put("traceId", event.traceId());
            }
            if (event.sessionId() != null && !event.sessionId().isEmpty()) {
                fields.put("sessionId", event.sessionId());
            }
            if (event.deviceId() != null && !event.deviceId().isEmpty()) {
                fields.put("deviceId", event.deviceId());
            }
            if (!event.attributes().isEmpty()) {
                fields.putAll(event.attributes());
            }
            YoLog.event(level, event.source(), event.code(), event.message(), fields, event.cause());
        }

        for (FaultSubscriber subscriber : subscribers) {
            try {
                subscriber.onFault(event);
            } catch (RuntimeException subscriberEx) {
                if (mirrorToLog) {
                    YoLog.w(LOG_TAG, "Fault subscriber threw exception: " + subscriberEx.getMessage(),
                            subscriberEx);
                }
            }
        }
        return event;
    }

    public void breadcrumb(
            @NonNull FaultDomain domain,
            @NonNull String category,
            @NonNull String message) {
        FaultBreadcrumb crumb = new FaultBreadcrumb(
                clockMs.getAsLong(), domain, category, message);
        synchronized (lock) {
            if (recentBreadcrumbs.size() >= breadcrumbCapacity) {
                recentBreadcrumbs.pollFirst();
            }
            recentBreadcrumbs.addLast(crumb);
        }
    }

    @NonNull
    public List<FaultEvent> recentFaults(int maxCount) {
        if (maxCount <= 0) {
            return List.of();
        }
        synchronized (lock) {
            List<FaultEvent> all = new ArrayList<>(recentFaults);
            if (all.size() <= maxCount) {
                return List.copyOf(all);
            }
            return List.copyOf(all.subList(all.size() - maxCount, all.size()));
        }
    }

    @NonNull
    public List<FaultBreadcrumb> recentBreadcrumbs(int maxCount) {
        if (maxCount <= 0) {
            return List.of();
        }
        synchronized (lock) {
            List<FaultBreadcrumb> all = new ArrayList<>(recentBreadcrumbs);
            if (all.size() <= maxCount) {
                return List.copyOf(all);
            }
            return List.copyOf(all.subList(all.size() - maxCount, all.size()));
        }
    }

    @NonNull
    public FaultMetrics metrics() {
        synchronized (lock) {
            return new FaultMetrics(
                    totalPublished.get(),
                    totalSuppressed.get(),
                    countsByDomain,
                    countsByCode);
        }
    }

    public void clear() {
        synchronized (lock) {
            recentFaults.clear();
            recentBreadcrumbs.clear();
            countsByDomain.clear();
            countsByCode.clear();
            dedupSlots.clear();
            totalPublished.set(0L);
            totalSuppressed.set(0L);
        }
    }

    @NonNull
    public String exportDiagnosticReport(int maxFaults, int maxBreadcrumbs, int maxLogs) {
        FaultMetrics m = metrics();
        List<FaultEvent> faults = recentFaults(maxFaults);
        List<FaultBreadcrumb> crumbs = recentBreadcrumbs(maxBreadcrumbs);
        List<LogRecord> logs = YoLog.recentRecords(maxLogs);

        StringBuilder sb = new StringBuilder(1024);
        sb.append("=== Unified Diagnostics Report ===\n");
        sb.append("faultTotal=").append(m.totalPublished())
                .append(" faultSuppressed=").append(m.totalSuppressed())
                .append(" logDropped=").append(YoLog.droppedCount())
                .append(" logFile=").append(YoLog.fileStatus())
                .append('\n');
        sb.append("countsByDomain=").append(m.countsByDomain()).append('\n');
        sb.append("countsByCode=").append(m.countsByCode()).append('\n');

        sb.append("\n-- Recent Faults (").append(faults.size()).append(") --\n");
        for (FaultEvent f : faults) {
            sb.append(f.timestampMs()).append(' ').append(f).append('\n');
        }
        sb.append("\n-- Recent Breadcrumbs (").append(crumbs.size()).append(") --\n");
        for (FaultBreadcrumb b : crumbs) {
            sb.append(b.timestampMs()).append(' ')
                    .append(b.domain().name()).append('/').append(b.category())
                    .append(": ").append(b.message()).append('\n');
        }
        sb.append("\n-- Recent Logs (").append(logs.size()).append(") --\n");
        for (LogRecord r : logs) {
            sb.append(r.timestampMillis()).append(' ')
                    .append(r.level().name()).append('/').append(r.tag())
                    .append(" [").append(r.threadName()).append("]: ")
                    .append(r.message());
            if (!r.context().isEmpty()) {
                sb.append(' ').append(r.context());
            }
            sb.append('\n');
        }
        return sb.toString();
    }

    @NonNull
    private static LogLevel toLogLevel(@NonNull FaultSeverity severity) {
        switch (severity) {
            case INFO:
                return LogLevel.INFO;
            case WARN:
                return LogLevel.WARN;
            case ERROR:
                return LogLevel.ERROR;
            case FATAL:
                return LogLevel.ASSERT;
        }
        return LogLevel.ERROR;
    }
}
