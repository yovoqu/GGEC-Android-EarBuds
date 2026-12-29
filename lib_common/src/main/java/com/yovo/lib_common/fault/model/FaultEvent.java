package com.yovo.lib_common.fault.model;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;

/**
 * 统一异常事件（纯契约，不可变）。
 */
public final class FaultEvent {

    private final long timestampMs;
    @NonNull
    private final String faultId;
    @NonNull
    private final FaultSeverity severity;
    @NonNull
    private final FaultDomain domain;
    @NonNull
    private final FaultHandling handling;
    @NonNull
    private final String code;
    @NonNull
    private final String source;
    @NonNull
    private final String message;
    private final boolean retryable;
    @Nullable
    private final String traceId;
    @Nullable
    private final String sessionId;
    @Nullable
    private final String deviceId;
    private final int suppressedCount;
    @NonNull
    private final Map<String, String> attributes;
    @Nullable
    private final Throwable cause;

    public FaultEvent(
            long timestampMs,
            @NonNull String faultId,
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
            int suppressedCount,
            @Nullable Map<String, String> attributes,
            @Nullable Throwable cause) {
        this.timestampMs = timestampMs;
        this.faultId = Objects.requireNonNull(faultId, "faultId");
        this.severity = Objects.requireNonNull(severity, "severity");
        this.domain = Objects.requireNonNull(domain, "domain");
        this.handling = Objects.requireNonNull(handling, "handling");
        this.code = Objects.requireNonNull(code, "code");
        this.source = Objects.requireNonNull(source, "source");
        this.message = Objects.requireNonNull(message, "message");
        this.retryable = retryable;
        this.traceId = traceId;
        this.sessionId = sessionId;
        this.deviceId = deviceId;
        this.suppressedCount = Math.max(0, suppressedCount);
        if (attributes == null || attributes.isEmpty()) {
            this.attributes = Collections.emptyMap();
        } else {
            this.attributes = Collections.unmodifiableMap(new LinkedHashMap<>(attributes));
        }
        this.cause = cause;
    }

    public long timestampMs() {
        return timestampMs;
    }

    @NonNull
    public String faultId() {
        return faultId;
    }

    @NonNull
    public FaultSeverity severity() {
        return severity;
    }

    @NonNull
    public FaultDomain domain() {
        return domain;
    }

    @NonNull
    public FaultHandling handling() {
        return handling;
    }

    @NonNull
    public String code() {
        return code;
    }

    @NonNull
    public String source() {
        return source;
    }

    @NonNull
    public String message() {
        return message;
    }

    public boolean retryable() {
        return retryable;
    }

    @Nullable
    public String traceId() {
        return traceId;
    }

    @Nullable
    public String sessionId() {
        return sessionId;
    }

    @Nullable
    public String deviceId() {
        return deviceId;
    }

    public int suppressedCount() {
        return suppressedCount;
    }

    @NonNull
    public Map<String, String> attributes() {
        return attributes;
    }

    @Nullable
    public Throwable cause() {
        return cause;
    }

    @NonNull
    public FaultEvent withSuppressedCount(int count) {
        if (count == this.suppressedCount) {
            return this;
        }
        return new FaultEvent(
                timestampMs,
                faultId,
                severity,
                domain,
                handling,
                code,
                source,
                message,
                retryable,
                traceId,
                sessionId,
                deviceId,
                count,
                attributes,
                cause);
    }

    @Override
    public String toString() {
        StringBuilder sb = new StringBuilder(160);
        sb.append(severity.name())
                .append('/')
                .append(domain.name())
                .append('(')
                .append(code)
                .append(") [")
                .append(source)
                .append("] ")
                .append(message);
        if (suppressedCount > 0) {
            sb.append(" (suppressed=").append(suppressedCount).append(')');
        }
        if (traceId != null && !traceId.isEmpty()) {
            sb.append(" trace=").append(traceId);
        }
        if (sessionId != null && !sessionId.isEmpty()) {
            sb.append(" session=").append(sessionId);
        }
        if (deviceId != null && !deviceId.isEmpty()) {
            sb.append(" device=").append(deviceId);
        }
        if (retryable) {
            sb.append(" retryable=true");
        }
        return sb.toString();
    }
}
