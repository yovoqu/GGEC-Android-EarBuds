package com.yovo.biz_agent.internal.kernel.mcp;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.yovo.biz_agent.internal.port.AgentClock;
import com.yovo.biz_agent.model.session.ContentPart;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * 线程安全的 MCP 只读资源 LRU + TTL 缓存，配合 {@code notifications/resources/updated} 自动失效。
 */
public final class McpResourceCache {

    public static final int DEFAULT_MAX_ENTRIES = 64;
    public static final long DEFAULT_TTL_MS = 60_000L;

    private record CacheEntry(@NonNull List<ContentPart> parts, long cachedAtMs) {
    }

    private final AgentClock clock;
    private final int maxEntries;
    private final long ttlMs;
    private final LinkedHashMap<String, CacheEntry> entries;

    public McpResourceCache(@NonNull AgentClock clock) {
        this(clock, DEFAULT_MAX_ENTRIES, DEFAULT_TTL_MS);
    }

    public McpResourceCache(@NonNull AgentClock clock, int maxEntries, long ttlMs) {
        this.clock = Objects.requireNonNull(clock, "clock");
        this.maxEntries = Math.max(1, maxEntries);
        this.ttlMs = Math.max(0L, ttlMs);
        this.entries = new LinkedHashMap<>(16, 0.75f, true) {
            @Override
            protected boolean removeEldestEntry(Map.Entry<String, CacheEntry> eldest) {
                return size() > McpResourceCache.this.maxEntries;
            }
        };
    }

    @Nullable
    public synchronized List<ContentPart> get(@NonNull String uri) {
        Objects.requireNonNull(uri, "uri");
        CacheEntry entry = entries.get(uri);
        if (entry == null) {
            return null;
        }
        if (ttlMs > 0L && (clock.nowMs() - entry.cachedAtMs()) > ttlMs) {
            entries.remove(uri);
            return null;
        }
        return entry.parts();
    }

    public synchronized void put(@NonNull String uri, @NonNull List<ContentPart> parts) {
        Objects.requireNonNull(uri, "uri");
        Objects.requireNonNull(parts, "parts");
        if (ttlMs == 0L) {
            return;
        }
        entries.put(uri, new CacheEntry(List.copyOf(parts), clock.nowMs()));
    }

    public synchronized void invalidate(@NonNull String uri) {
        Objects.requireNonNull(uri, "uri");
        entries.remove(uri);
    }

    public synchronized void clear() {
        entries.clear();
    }

    public synchronized int size() {
        return entries.size();
    }
}
