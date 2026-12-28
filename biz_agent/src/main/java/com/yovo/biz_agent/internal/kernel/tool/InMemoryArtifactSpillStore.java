package com.yovo.biz_agent.internal.kernel.tool;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.yovo.biz_agent.internal.port.ArtifactSpillPort;

import java.nio.charset.StandardCharsets;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 内存型大产物卸载存储（纯 Java 21，带容量上限 LRU 淘汰，适用于无持久化测试与轻量运行时）。
 */
public final class InMemoryArtifactSpillStore implements ArtifactSpillPort {

    public static final int DEFAULT_PREVIEW_CHARS = 512;
    public static final int DEFAULT_MAX_ENTRIES = 256;
    private static final int MAX_SLICE_CHARS = 32_768;

    private record StoredEntry(@NonNull String mimeType, long byteSize, @NonNull String text) {
    }

    private final int previewChars;
    private final int maxEntries;
    private final AtomicLong sequence = new AtomicLong(0L);
    private final Map<String, StoredEntry> entries = new LinkedHashMap<>(32, 0.75f, true);

    public InMemoryArtifactSpillStore() {
        this(DEFAULT_PREVIEW_CHARS, DEFAULT_MAX_ENTRIES);
    }

    public InMemoryArtifactSpillStore(int previewChars, int maxEntries) {
        this.previewChars = Math.max(64, previewChars);
        this.maxEntries = Math.max(8, maxEntries);
    }

    @NonNull
    @Override
    public SpilledArtifact spill(
            @NonNull String sessionId,
            @NonNull String runId,
            @NonNull String label,
            @NonNull String mimeType,
            @NonNull byte[] bytes) {
        Objects.requireNonNull(sessionId, "sessionId");
        Objects.requireNonNull(runId, "runId");
        Objects.requireNonNull(label, "label");
        Objects.requireNonNull(mimeType, "mimeType");
        Objects.requireNonNull(bytes, "bytes");

        String safeSession = ToolNamespaceResolver.sanitizeSegment(sessionId);
        String safeRun = ToolNamespaceResolver.sanitizeSegment(runId);
        String safeLabel = ToolNamespaceResolver.sanitizeSegment(label);
        long seq = sequence.incrementAndGet();
        String uri = "artifact://mem/" + safeSession + "/" + safeRun + "/" + seq + "-" + safeLabel;

        String text = new String(bytes, StandardCharsets.UTF_8);
        String preview = text.length() <= previewChars
                ? text
                : text.substring(0, previewChars);

        synchronized (this) {
            entries.put(uri, new StoredEntry(mimeType, bytes.length, text));
            evictIfNeededLocked();
        }
        return new SpilledArtifact(uri, mimeType, bytes.length, preview);
    }

    @Nullable
    @Override
    public String readSlice(@NonNull String uri, int offset, int maxChars) {
        ArtifactSlice slice = readSliceDetailed(uri, offset, maxChars);
        return slice == null ? null : slice.content();
    }

    @Nullable
    @Override
    public ArtifactSlice readSliceDetailed(@NonNull String uri, int offset, int maxChars) {
        Objects.requireNonNull(uri, "uri");
        StoredEntry entry;
        synchronized (this) {
            entry = entries.get(uri);
        }
        if (entry == null) {
            return null;
        }
        int safeOffset = Math.max(0, offset);
        int safeMax = Math.max(1, Math.min(MAX_SLICE_CHARS, maxChars));
        String text = entry.text();
        int total = text.length();
        if (safeOffset >= total) {
            return new ArtifactSlice(uri, safeOffset, total, "", false);
        }
        int end = Math.min(total, safeOffset + safeMax);
        return new ArtifactSlice(uri, safeOffset, total, text.substring(safeOffset, end), end < total);
    }

    public synchronized int size() {
        return entries.size();
    }

    public synchronized void clear() {
        entries.clear();
    }

    private void evictIfNeededLocked() {
        if (entries.size() <= maxEntries) {
            return;
        }
        Iterator<Map.Entry<String, StoredEntry>> it = entries.entrySet().iterator();
        while (entries.size() > maxEntries && it.hasNext()) {
            it.next();
            it.remove();
        }
    }
}
