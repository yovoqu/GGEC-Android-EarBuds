package com.yovo.biz_agent.internal.port;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.util.Objects;

/**
 * 大型工具输出产物卸载与分页重读端口（替换暴力截断丢数据，超过 8KB 自动落盘并返回 ArtifactRef）。
 */
public interface ArtifactSpillPort {

    /** 卸载产物元数据与截断预览。 */
    record SpilledArtifact(
            @NonNull String uri,
            @NonNull String mimeType,
            long byteSize,
            @NonNull String preview) {

        public SpilledArtifact {
            Objects.requireNonNull(uri, "uri");
            Objects.requireNonNull(mimeType, "mimeType");
            Objects.requireNonNull(preview, "preview");
            if (uri.isBlank()) {
                throw new IllegalArgumentException("uri must not be blank");
            }
            byteSize = Math.max(0L, byteSize);
        }
    }

    /** 分页切片读取详情（供内置 read_artifact 工具向模型提供精确翻页指针）。 */
    record ArtifactSlice(
            @NonNull String uri,
            int offset,
            int totalChars,
            @NonNull String content,
            boolean hasMore) {

        public ArtifactSlice {
            Objects.requireNonNull(uri, "uri");
            Objects.requireNonNull(content, "content");
            offset = Math.max(0, offset);
            totalChars = Math.max(0, totalChars);
        }

        public int nextOffset() {
            return offset + content.length();
        }
    }

    /**
     * 将超出阈值的工具原始输出卸载至产物存储。
     *
     * @param sessionId 会话标识
     * @param runId     本次运行/回合标识
     * @param label     可读标签（通常为 toolName 与 callId 组合）
     * @param mimeType  内容 MIME 类型（如 application/json、text/plain）
     * @param bytes     UTF-8 或二进制原始载荷
     * @return 产物引用与前缀预览
     */
    @NonNull
    SpilledArtifact spill(
            @NonNull String sessionId,
            @NonNull String runId,
            @NonNull String label,
            @NonNull String mimeType,
            @NonNull byte[] bytes);

    /**
     * 按字符偏移量分页读取已卸载产物的切片内容。
     *
     * @param uri      产物 URI
     * @param offset   起始字符偏移（>= 0）
     * @param maxChars 最大读取字符数（> 0）
     * @return 切片文本；若产物不存在则返回 {@code null}
     */
    @Nullable
    String readSlice(@NonNull String uri, int offset, int maxChars);

    /**
     * 读取包含总长度与翻页标记的切片详情。
     */
    @Nullable
    default ArtifactSlice readSliceDetailed(@NonNull String uri, int offset, int maxChars) {
        String content = readSlice(uri, offset, maxChars);
        if (content == null) {
            return null;
        }
        int safeOffset = Math.max(0, offset);
        return new ArtifactSlice(uri, safeOffset, safeOffset + content.length(), content, false);
    }
}
