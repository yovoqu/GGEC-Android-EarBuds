package com.yovo.lib_common.fault.model;

import androidx.annotation.NonNull;

import java.util.Objects;

/**
 * 异常诊断面包屑记录（用于还原崩溃或故障前的关键状态迁移与事件序列）。
 */
public final class FaultBreadcrumb {

    private final long timestampMs;
    @NonNull
    private final FaultDomain domain;
    @NonNull
    private final String category;
    @NonNull
    private final String message;

    public FaultBreadcrumb(
            long timestampMs,
            @NonNull FaultDomain domain,
            @NonNull String category,
            @NonNull String message) {
        this.timestampMs = timestampMs;
        this.domain = Objects.requireNonNull(domain, "domain");
        this.category = Objects.requireNonNull(category, "category");
        this.message = Objects.requireNonNull(message, "message");
    }

    public long timestampMs() {
        return timestampMs;
    }

    @NonNull
    public FaultDomain domain() {
        return domain;
    }

    @NonNull
    public String category() {
        return category;
    }

    @NonNull
    public String message() {
        return message;
    }
}
