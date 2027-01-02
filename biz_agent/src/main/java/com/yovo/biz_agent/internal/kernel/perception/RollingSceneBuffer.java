package com.yovo.biz_agent.internal.kernel.perception;

import androidx.annotation.NonNull;

import com.yovo.biz_agent.internal.port.AgentClock;
import com.yovo.biz_agent.model.perception.RollingSceneSnapshot;
import com.yovo.biz_agent.model.perception.SceneObservation;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.List;
import java.util.Objects;

/**
 * Thread-safe bounded rolling scene memory buffer (default TTL 15 minutes, max 20 observations).
 *
 * <p>Enforces the privacy shield invariant: any observation with {@code privacySensitive == true}
 * is never retained in the rolling buffer and never exposed to prompt snapshots.</p>
 */
public final class RollingSceneBuffer {

    public static final long DEFAULT_TTL_MS = 15L * 60_000L;
    public static final int DEFAULT_MAX_ITEMS = 20;

    private final AgentClock clock;
    private final long ttlMs;
    private final int maxItems;
    private final Deque<SceneObservation> buffer = new ArrayDeque<>();

    public RollingSceneBuffer(@NonNull AgentClock clock) {
        this(clock, DEFAULT_TTL_MS, DEFAULT_MAX_ITEMS);
    }

    public RollingSceneBuffer(@NonNull AgentClock clock, long ttlMs, int maxItems) {
        this.clock = Objects.requireNonNull(clock, "clock");
        if (ttlMs <= 0L) {
            throw new IllegalArgumentException("ttlMs must be > 0");
        }
        if (maxItems < 1) {
            throw new IllegalArgumentException("maxItems must be >= 1");
        }
        this.ttlMs = ttlMs;
        this.maxItems = maxItems;
    }

    /**
     * Records a new observation if it is non-private.
     *
     * @return {@code true} if stored; {@code false} if shielded due to {@code privacySensitive == true}
     */
    public synchronized boolean record(@NonNull SceneObservation observation) {
        Objects.requireNonNull(observation, "observation");
        long now = clock.nowMs();
        pruneExpiredLocked(now);
        if (observation.privacySensitive()) {
            return false;
        }
        buffer.addLast(observation);
        while (buffer.size() > maxItems) {
            buffer.pollFirst();
        }
        return true;
    }

    @NonNull
    public synchronized RollingSceneSnapshot snapshot() {
        long now = clock.nowMs();
        pruneExpiredLocked(now);
        if (buffer.isEmpty()) {
            return RollingSceneSnapshot.EMPTY;
        }
        return new RollingSceneSnapshot(List.copyOf(buffer), now);
    }

    public synchronized int size() {
        pruneExpiredLocked(clock.nowMs());
        return buffer.size();
    }

    public synchronized void clear() {
        buffer.clear();
    }

    private void pruneExpiredLocked(long nowMs) {
        while (!buffer.isEmpty()) {
            SceneObservation oldest = buffer.peekFirst();
            if (oldest != null && (nowMs - oldest.observedAtMs()) > ttlMs) {
                buffer.pollFirst();
            } else {
                break;
            }
        }
    }
}
