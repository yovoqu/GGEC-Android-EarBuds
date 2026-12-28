package com.yovo.biz_agent.internal.kernel.tool;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.yovo.biz_agent.internal.kernel.storage.AtomicFileCodec;
import com.yovo.biz_agent.internal.port.AgentLogger;
import com.yovo.biz_agent.internal.port.ArtifactSpillPort;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 基于本地文件系统的崩溃安全大产物卸载存储（纯 Java 21，原子写入 + 路径穿越防护 + 按需分页读取）。
 */
public final class FileArtifactSpillStore implements ArtifactSpillPort {

    public static final int DEFAULT_PREVIEW_CHARS = 512;
    private static final int MAX_SLICE_CHARS = 32_768;
    private static final String URI_PREFIX = "artifact://file/";
    private static final String TAG = "FileArtifactSpillStore";

    private final File artifactsRoot;
    private final AgentLogger logger;
    private final int previewChars;
    private final AtomicLong sequence = new AtomicLong(0L);

    public FileArtifactSpillStore(@NonNull File storageRoot, @NonNull AgentLogger logger) {
        this(storageRoot, logger, DEFAULT_PREVIEW_CHARS);
    }

    public FileArtifactSpillStore(@NonNull File storageRoot, @NonNull AgentLogger logger, int previewChars) {
        Objects.requireNonNull(storageRoot, "storageRoot");
        this.artifactsRoot = new File(storageRoot, "artifacts");
        this.logger = Objects.requireNonNull(logger, "logger");
        this.previewChars = Math.max(64, previewChars);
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
        long seq = sequence.incrementAndGet();
        String fileName = seq + "-" + safeLabel + "." + ext;

        String relativePath = safeSession + "/" + safeRun + "/" + fileName;
        File target = new File(new File(new File(artifactsRoot, safeSession), safeRun), fileName);
        String text = new String(bytes, StandardCharsets.UTF_8);
        String preview = text.length() <= previewChars
                ? text
                : text.substring(0, previewChars);

        try {
            AtomicFileCodec.writeUtf8Atomic(target, text);
        } catch (IOException ex) {
            logger.e(TAG, "Failed to spill artifact to disk: " + relativePath, ex);
            throw new IllegalStateException("Failed to write spilled artifact: " + relativePath, ex);
        }
        return new SpilledArtifact(URI_PREFIX + relativePath, mimeType, bytes.length, preview);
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
