package com.yovo.lib_common.fault.model;

import androidx.annotation.NonNull;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 异常总线聚合统计快照。
 */
public final class FaultMetrics {

    private final long totalPublished;
    private final long totalSuppressed;
    @NonNull
    private final Map<FaultDomain, Long> countsByDomain;
    @NonNull
    private final Map<String, Long> countsByCode;

    public FaultMetrics(
            long totalPublished,
            long totalSuppressed,
            @NonNull Map<FaultDomain, Long> countsByDomain,
            @NonNull Map<String, Long> countsByCode) {
        this.totalPublished = totalPublished;
        this.totalSuppressed = totalSuppressed;
        this.countsByDomain = Collections.unmodifiableMap(new LinkedHashMap<>(countsByDomain));
        this.countsByCode = Collections.unmodifiableMap(new LinkedHashMap<>(countsByCode));
    }

    public long totalPublished() {
        return totalPublished;
    }

    public long totalSuppressed() {
        return totalSuppressed;
    }

    @NonNull
    public Map<FaultDomain, Long> countsByDomain() {
        return countsByDomain;
    }

    @NonNull
    public Map<String, Long> countsByCode() {
        return countsByCode;
    }
}
