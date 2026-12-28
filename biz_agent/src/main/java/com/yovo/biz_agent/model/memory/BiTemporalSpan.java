package com.yovo.biz_agent.model.memory;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

/**
 * 双时态时间区间（Bi-Temporal Span）：
 * <ul>
 *   <li>事件/现实世界有效时间（Valid Time）：{@code [validFromMs, validUntilMs)}，{@code validUntilMs == null} 表示当前仍有效。</li>
 *   <li>系统记录/事务时间（Transaction Time）：{@code recordedAtMs} 与 {@code invalidatedAtMs}。</li>
 * </ul>
 */
public record BiTemporalSpan(
        long validFromMs,
        @Nullable Long validUntilMs,
        long recordedAtMs,
        @Nullable Long invalidatedAtMs) {

    public BiTemporalSpan {
        if (validUntilMs != null && validUntilMs < validFromMs) {
            validUntilMs = validFromMs;
        }
        if (invalidatedAtMs != null && invalidatedAtMs < recordedAtMs) {
            invalidatedAtMs = recordedAtMs;
        }
    }

    @NonNull
    public static BiTemporalSpan activeFrom(long validFromMs, long recordedAtMs) {
        return new BiTemporalSpan(validFromMs, null, recordedAtMs, null);
    }

    @NonNull
    public static BiTemporalSpan activeAt(long nowMs) {
        return new BiTemporalSpan(nowMs, null, nowMs, null);
    }

    public boolean isCurrentlyValid() {
        return validUntilMs == null && invalidatedAtMs == null;
    }

    /**
     * 判断事实在指定现实世界时间点 {@code timestampMs} 是否有效（左闭右开区间 {@code [validFromMs, validUntilMs)}）。
     */
    public boolean isValidAt(long timestampMs) {
        if (timestampMs < validFromMs) {
            return false;
        }
        return validUntilMs == null || timestampMs < validUntilMs;
    }

    @NonNull
    public BiTemporalSpan supersede(long newValidFromMs, long nowMs) {
        long clampedUntil = Math.max(validFromMs, newValidFromMs);
        long clampedInvalidated = Math.max(recordedAtMs, nowMs);
        return new BiTemporalSpan(validFromMs, clampedUntil, recordedAtMs, clampedInvalidated);
    }

    @NonNull
    public BiTemporalSpan expire(long nowMs) {
        long clampedUntil = Math.max(validFromMs, nowMs);
        long clampedInvalidated = Math.max(recordedAtMs, nowMs);
        return new BiTemporalSpan(validFromMs, clampedUntil, recordedAtMs, clampedInvalidated);
    }

    @NonNull
    public BiTemporalSpan reactivate() {
        return new BiTemporalSpan(validFromMs, null, recordedAtMs, null);
    }
}
