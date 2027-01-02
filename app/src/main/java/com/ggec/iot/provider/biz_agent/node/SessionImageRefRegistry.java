package com.ggec.iot.provider.biz_agent.node;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 会话隔离的短期图像引用内存表（线程安全两级有界 LRU：最多保留 8 个会话，每会话最多 16 帧）：
 * <ul>
 *   <li>每次 {@code get_camera_image} 等视觉工具返回图像附件时，按 {@code sessionId} 隔离登记 {@code image_ref_id -> Entry}；</li>
 *   <li>供本机 {@code save_image_to_album} 工具在当前 {@code sessionId} 内按 {@code image_ref_id} 或 {@link #latest(String)} 零 Base64 索引原始帧，严防跨会话照片串台；</li>
 *   <li>原始字节仅驻留有界内存，绝不自动落盘。</li>
 * </ul>
 */
public final class SessionImageRefRegistry {

    public static final int DEFAULT_MAX_ENTRIES_PER_SESSION = 16;
    public static final int DEFAULT_MAX_ENTRIES = DEFAULT_MAX_ENTRIES_PER_SESSION;
    public static final int DEFAULT_MAX_SESSIONS = 8;
    private static final String LEGACY_UNSCOPED_BUCKET = "__legacy_unscoped__";
    private static final String EPHEMERAL_BUCKET_PREFIX = "__ephemeral__";

    public record Entry(
            @NonNull String imageRefId,
            @NonNull byte[] bytes,
            @NonNull String mimeType,
            long capturedAtMs) {

        public Entry {
            Objects.requireNonNull(imageRefId, "imageRefId");
            if (imageRefId.isBlank()) {
                throw new IllegalArgumentException("imageRefId must not be blank");
            }
            Objects.requireNonNull(bytes, "bytes");
            bytes = Arrays.copyOf(bytes, bytes.length);
            mimeType = (mimeType == null || mimeType.isBlank()) ? "image/jpeg" : mimeType.trim();
            capturedAtMs = Math.max(0L, capturedAtMs);
        }

        @NonNull
        @Override
        public byte[] bytes() {
            return Arrays.copyOf(bytes, bytes.length);
        }

        public int byteLength() {
            return bytes.length;
        }

        @Override
        public boolean equals(Object other) {
            if (this == other) {
                return true;
            }
            if (!(other instanceof Entry that)) {
                return false;
            }
            return capturedAtMs == that.capturedAtMs
                    && Objects.equals(imageRefId, that.imageRefId)
                    && Objects.equals(mimeType, that.mimeType)
                    && Arrays.equals(bytes, that.bytes);
        }

        @Override
        public int hashCode() {
            int result = Objects.hash(imageRefId, mimeType, capturedAtMs);
            result = 31 * result + Arrays.hashCode(bytes);
            return result;
        }

        @NonNull
        @Override
        public String toString() {
            return "Entry[imageRefId=" + imageRefId
                    + ", byteLength=" + bytes.length
                    + ", mimeType=" + mimeType
                    + ", capturedAtMs=" + capturedAtMs + "]";
        }
    }

    private record Stored(Entry entry, long putSequence) {
    }

    private final class SessionBucket {
        private final LinkedHashMap<String, Stored> entries =
                new LinkedHashMap<>(Math.min(maxEntriesPerSession, 16) + 1, 0.75f, true) {
                    @Override
                    protected boolean removeEldestEntry(Map.Entry<String, Stored> eldest) {
                        return size() > maxEntriesPerSession;
                    }
                };

        void put(@NonNull String refId, @NonNull Stored stored) {
            entries.put(refId, stored);
        }

        @Nullable
        Entry get(@NonNull String refId) {
            Stored stored = entries.get(refId);
            return stored != null ? stored.entry() : null;
        }

        @Nullable
        Entry latest() {
            Stored newest = null;
            for (Stored candidate : entries.values()) {
                if (newest == null || candidate.putSequence() > newest.putSequence()) {
                    newest = candidate;
                }
            }
            return newest != null ? newest.entry() : null;
        }

        int size() {
            return entries.size();
        }
    }

    private final int maxEntriesPerSession;
    private final int maxSessions;
    private final AtomicLong refIdCounter = new AtomicLong(0L);
    private final AtomicLong putSequenceCounter = new AtomicLong(0L);
    private final AtomicLong ephemeralBucketCounter = new AtomicLong(0L);
    private final LinkedHashMap<String, SessionBucket> sessions;

    public SessionImageRefRegistry() {
        this(DEFAULT_MAX_ENTRIES_PER_SESSION, DEFAULT_MAX_SESSIONS);
    }

    public SessionImageRefRegistry(int maxEntriesPerSession) {
        this(maxEntriesPerSession, DEFAULT_MAX_SESSIONS);
    }

    public SessionImageRefRegistry(int maxEntriesPerSession, int maxSessions) {
        if (maxEntriesPerSession <= 0) {
            throw new IllegalArgumentException("maxEntriesPerSession must be positive: " + maxEntriesPerSession);
        }
        if (maxSessions <= 0) {
            throw new IllegalArgumentException("maxSessions must be positive: " + maxSessions);
        }
        this.maxEntriesPerSession = maxEntriesPerSession;
        this.maxSessions = maxSessions;
        this.sessions = new LinkedHashMap<>(Math.min(maxSessions, 8) + 1, 0.75f, true) {
            @Override
            protected boolean removeEldestEntry(Map.Entry<String, SessionBucket> eldest) {
                return size() > SessionImageRefRegistry.this.maxSessions;
            }
        };
    }

    @NonNull
    public String nextGeneratedRefId() {
        return "img_turn_" + refIdCounter.incrementAndGet();
    }

    @NonNull
    public synchronized Entry register(
            @Nullable String sessionId,
            @NonNull String imageRefId,
            @NonNull byte[] bytes,
            @NonNull String mimeType,
            long capturedAtMs) {
        Objects.requireNonNull(imageRefId, "imageRefId");
        Objects.requireNonNull(bytes, "bytes");
        String bucketKey = (sessionId == null || sessionId.isBlank())
                ? EPHEMERAL_BUCKET_PREFIX + ephemeralBucketCounter.incrementAndGet()
                : sessionId.trim();
        return registerIntoBucket(bucketKey, imageRefId, bytes, mimeType, capturedAtMs);
    }

    @NonNull
    public synchronized Entry put(
            @NonNull String imageRefId,
            @NonNull byte[] bytes,
            @NonNull String mimeType,
            long capturedAtMs) {
        return registerIntoBucket(LEGACY_UNSCOPED_BUCKET, imageRefId, bytes, mimeType, capturedAtMs);
    }

    @Nullable
    public synchronized Entry get(@Nullable String sessionId, @Nullable String imageRefId) {
        if (sessionId == null || sessionId.isBlank() || imageRefId == null || imageRefId.isBlank()) {
            return null;
        }
        return getFromBucket(sessionId.trim(), imageRefId.trim());
    }

    @Nullable
    public synchronized Entry get(@Nullable String imageRefId) {
        if (imageRefId == null || imageRefId.isBlank()) {
            return null;
        }
        return getFromBucket(LEGACY_UNSCOPED_BUCKET, imageRefId.trim());
    }

    /** 返回指定会话中最近一次登记的图像帧；若为空或 {@code sessionId} 缺失则返回 {@code null}。 */
    @Nullable
    public synchronized Entry latest(@Nullable String sessionId) {
        if (sessionId == null || sessionId.isBlank()) {
            return null;
        }
        return latestFromBucket(sessionId.trim());
    }

    /** 返回无会话便捷桶中最近一次登记的图像帧；若为空则返回 {@code null}。 */
    @Nullable
    public synchronized Entry latest() {
        return latestFromBucket(LEGACY_UNSCOPED_BUCKET);
    }

    public synchronized void clearSession(@Nullable String sessionId) {
        if (sessionId == null || sessionId.isBlank()) {
            return;
        }
        sessions.remove(sessionId.trim());
    }

    public synchronized int size(@Nullable String sessionId) {
        if (sessionId == null || sessionId.isBlank()) {
            return 0;
        }
        SessionBucket bucket = sessions.get(sessionId.trim());
        return bucket != null ? bucket.size() : 0;
    }

    public synchronized int sessionCount() {
        return sessions.size();
    }

    public synchronized int size() {
        int total = 0;
        for (SessionBucket bucket : sessions.values()) {
            total += bucket.size();
        }
        return total;
    }

    public synchronized void clear() {
        sessions.clear();
    }

    @NonNull
    private Entry registerIntoBucket(
            @NonNull String bucketKey,
            @NonNull String imageRefId,
            @NonNull byte[] bytes,
            @NonNull String mimeType,
            long capturedAtMs) {
        String normalizedId = imageRefId.trim();
        Entry entry = new Entry(normalizedId, bytes, mimeType, capturedAtMs);
        SessionBucket bucket = sessions.get(bucketKey);
        if (bucket == null) {
            bucket = new SessionBucket();
            sessions.put(bucketKey, bucket);
        }
        bucket.put(normalizedId, new Stored(entry, putSequenceCounter.incrementAndGet()));
        return entry;
    }

    @Nullable
    private Entry getFromBucket(@NonNull String bucketKey, @NonNull String normalizedId) {
        SessionBucket bucket = sessions.get(bucketKey);
        return bucket != null ? bucket.get(normalizedId) : null;
    }

    @Nullable
    private Entry latestFromBucket(@NonNull String bucketKey) {
        SessionBucket bucket = sessions.get(bucketKey);
        return bucket != null ? bucket.latest() : null;
    }
}
