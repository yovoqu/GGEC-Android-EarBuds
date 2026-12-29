package com.yovo.biz_agent.internal.kernel.tool;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.yovo.biz_agent.internal.kernel.storage.AtomicFileCodec;
import com.yovo.biz_agent.internal.port.AgentClock;
import com.yovo.biz_agent.internal.port.AgentLogger;
import com.yovo.biz_agent.internal.port.ArtifactSpillPort;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 基于本地文件系统的崩溃安全大产物卸载存储（纯 Java 21，原子写入 + 路径穿越防护 + TTL/容量 LRU 清理 + 按需分页读取）。
 * <p>构造参数 {@code artifactsDir} 即为产物卸载根目录本身，不再隐式追加 {@code artifacts/} 子目录，
 * 以彻底消除 {@code artifacts/artifacts/} 双重嵌套。</p>
 */
public final class FileArtifactSpillStore implements ArtifactSpillPort {

    public static final int DEFAULT_PREVIEW_CHARS = 512;
    public static final long DEFAULT_TTL_MS = 7L * 24L * 60L * 60L * 1_000L;
    public static final long DEFAULT_MAX_TOTAL_BYTES = 64L * 1024L * 1024L;

    private static final int MAX_SLICE_CHARS = 32_768;
    private static final String URI_PREFIX = "artifact://file/";
    private static final String TAG = "FileArtifactSpillStore";

    private record StoredFileEntry(@NonNull File file, long lastModifiedMs, long byteSize) {
    }

    private final File artifactsRoot;
    private final AgentLogger logger;
    private final AgentClock clock;
    private final int previewChars;
    private final long ttlMs;
    private final long maxTotalBytes;
    private final AtomicLong sequence = new AtomicLong(0L);
    private final Object cleanupLock = new Object();

    /**
     * @param artifactsDir 产物卸载根目录本身（调用方可直接传入 {@code new File(storageRoot, "artifacts")}）
     * @param logger       日志端口
     */
    public FileArtifactSpillStore(@NonNull File artifactsDir, @NonNull AgentLogger logger) {
        this(artifactsDir, logger, DEFAULT_PREVIEW_CHARS, DEFAULT_TTL_MS, DEFAULT_MAX_TOTAL_BYTES,
                System::currentTimeMillis);
    }

    /**
     * @param artifactsDir 产物卸载根目录本身
     * @param logger       日志端口
     * @param previewChars 内联预览字符数上限
     */
    public FileArtifactSpillStore(@NonNull File artifactsDir, @NonNull AgentLogger logger, int previewChars) {
        this(artifactsDir, logger, previewChars, DEFAULT_TTL_MS, DEFAULT_MAX_TOTAL_BYTES,
                System::currentTimeMillis);
    }

    /**
     * @param artifactsDir  产物卸载根目录本身
     * @param logger        日志端口
     * @param previewChars  内联预览字符数上限
     * @param ttlMs         产物保留 TTL（毫秒），超过后自动清理
     * @param maxTotalBytes 产物目录总字节容量上限，超过后按最久未修改优先淘汰
     * @param clock         时钟端口（用于确定性 TTL 校验与单测）
     */
    public FileArtifactSpillStore(
            @NonNull File artifactsDir,
            @NonNull AgentLogger logger,
            int previewChars,
            long ttlMs,
            long maxTotalBytes,
            @NonNull AgentClock clock) {
        this.artifactsRoot = Objects.requireNonNull(artifactsDir, "artifactsDir");
        this.logger = Objects.requireNonNull(logger, "logger");
        this.clock = Objects.requireNonNull(clock, "clock");
        this.previewChars = Math.max(64, previewChars);
        this.ttlMs = Math.max(1_000L, ttlMs);
        this.maxTotalBytes = Math.max(1_024L, maxTotalBytes);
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
        String ext = extensionForMime(mimeType);
        long nowMs = clock.nowMs();
        long seq = sequence.incrementAndGet();
        String uniquePart = UUID.randomUUID().toString().replace("-", "").substring(0, 8);
        String fileName = nowMs + "-" + uniquePart + "-" + seq + "-" + safeLabel + "." + ext;

        String relativePath = safeSession + "/" + safeRun + "/" + fileName;
        File target = new File(new File(new File(artifactsRoot, safeSession), safeRun), fileName);
        String text = new String(bytes, StandardCharsets.UTF_8);
        String preview = text.length() <= previewChars
                ? text
                : text.substring(0, previewChars);

        try {
            AtomicFileCodec.writeUtf8Atomic(target, text);
            if (nowMs >= 0L && !target.setLastModified(nowMs)) {
                logger.w(TAG, "Unable to align artifact mtime with clock for: " + relativePath);
            }
        } catch (IOException ex) {
            logger.e(TAG, "Failed to spill artifact to disk: " + relativePath, ex);
            throw new IllegalStateException("Failed to write spilled artifact: " + relativePath, ex);
        }
        cleanupIfNeeded();
        return new SpilledArtifact(URI_PREFIX + relativePath, mimeType, bytes.length, preview);
    }

    /**
     * 执行一次 TTL + LRU 容量上限磁盘清扫，返回本次删除的文件数量。
     */
    public int cleanupIfNeeded() {
        synchronized (cleanupLock) {
            if (!artifactsRoot.exists() || !artifactsRoot.isDirectory()) {
                return 0;
            }
            List<StoredFileEntry> files = new ArrayList<>();
            collectFiles(artifactsRoot, files);
            if (files.isEmpty()) {
                return 0;
            }
            long nowMs = clock.nowMs();
            long expireBeforeMs = nowMs - ttlMs;
            int deleted = 0;
            long remainingBytes = 0L;
            List<StoredFileEntry> survivors = new ArrayList<>(files.size());

            for (StoredFileEntry entry : files) {
                if (entry.lastModifiedMs() < expireBeforeMs) {
                    if (deleteQuietly(entry.file())) {
                        deleted++;
                    }
                } else {
                    survivors.add(entry);
                    remainingBytes += entry.byteSize();
                }
            }

            if (remainingBytes > maxTotalBytes) {
                survivors.sort(Comparator.comparingLong(StoredFileEntry::lastModifiedMs)
                        .thenComparing(e -> e.file().getPath()));
                for (StoredFileEntry entry : survivors) {
                    if (remainingBytes <= maxTotalBytes) {
                        break;
                    }
                    if (deleteQuietly(entry.file())) {
                        remainingBytes -= entry.byteSize();
                        deleted++;
                    }
                }
            }

            if (deleted > 0) {
                pruneEmptyDirs(artifactsRoot, false);
            }
            return deleted;
        }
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
        File target = resolveSafeFile(uri);
        if (target == null) {
            return null;
        }
        try {
            String text = AtomicFileCodec.readUtf8OrNull(target);
            if (text == null) {
                return null;
            }
            int safeOffset = Math.max(0, offset);
            int safeMax = Math.max(1, Math.min(MAX_SLICE_CHARS, maxChars));
            int total = text.length();
            if (safeOffset >= total) {
                return new ArtifactSlice(uri, safeOffset, total, "", false);
            }
            int end = Math.min(total, safeOffset + safeMax);
            return new ArtifactSlice(uri, safeOffset, total, text.substring(safeOffset, end), end < total);
        } catch (IOException ex) {
            logger.e(TAG, "Failed to read spilled artifact: " + uri, ex);
            return null;
        }
    }

    @Nullable
    private File resolveSafeFile(@NonNull String uri) {
        if (!uri.startsWith(URI_PREFIX)) {
            return null;
        }
        String rel = uri.substring(URI_PREFIX.length());
        if (rel.isEmpty() || rel.contains("..") || rel.contains("\\") || rel.startsWith("/")) {
            return null;
        }
        try {
            String canonicalRoot = artifactsRoot.getCanonicalPath();
            File candidate = new File(artifactsRoot, rel);
            String canonicalTarget = candidate.getCanonicalPath();
            if (!canonicalTarget.startsWith(canonicalRoot + File.separator)) {
                return null;
            }
            return candidate;
        } catch (IOException ex) {
            return null;
        }
    }

    private void collectFiles(@NonNull File dir, @NonNull List<StoredFileEntry> out) {
        File[] children = dir.listFiles();
        if (children == null) {
            return;
        }
        for (File child : children) {
            if (child.isDirectory()) {
                collectFiles(child, out);
            } else if (child.isFile()) {
                out.add(new StoredFileEntry(child, child.lastModified(), Math.max(0L, child.length())));
            }
        }
    }

    private boolean deleteQuietly(@NonNull File file) {
        if (file.delete()) {
            return true;
        }
        return !file.exists();
    }

    private void pruneEmptyDirs(@NonNull File dir, boolean deleteSelfIfEmpty) {
        File[] children = dir.listFiles();
        if (children != null) {
            for (File child : children) {
                if (child.isDirectory()) {
                    pruneEmptyDirs(child, true);
                }
            }
        }
        if (deleteSelfIfEmpty) {
            File[] remaining = dir.listFiles();
            if (remaining != null && remaining.length == 0) {
                dir.delete();
            }
        }
    }

    @NonNull
    private static String extensionForMime(@NonNull String mimeType) {
        String lower = mimeType.toLowerCase(Locale.ROOT);
        if (lower.contains("json")) {
            return "json";
        }
        if (lower.contains("markdown")) {
            return "md";
        }
        return "txt";
    }
}
