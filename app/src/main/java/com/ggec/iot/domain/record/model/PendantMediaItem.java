package com.ggec.iot.domain.record.model;

/**
 * AV 调试媒体文件（GGECRecord/audioimg 下）的领域快照：图片或音频。
 */
public final class PendantMediaItem {

    public enum Kind {
        IMAGE,
        AUDIO
    }

    private final String absolutePath;
    private final String fileName;
    private final long sizeBytes;
    private final long lastModifiedMs;
    private final Kind kind;

    public PendantMediaItem(String absolutePath,
                            String fileName,
                            long sizeBytes,
                            long lastModifiedMs,
                            Kind kind) {
        this.absolutePath = absolutePath == null ? "" : absolutePath;
        this.fileName = fileName == null ? "" : fileName;
        this.sizeBytes = Math.max(0L, sizeBytes);
        this.lastModifiedMs = Math.max(0L, lastModifiedMs);
        this.kind = kind == null ? Kind.AUDIO : kind;
    }

    public String absolutePath() {
        return absolutePath;
    }

    public String fileName() {
        return fileName;
    }

    public long sizeBytes() {
        return sizeBytes;
    }

    public long lastModifiedMs() {
        return lastModifiedMs;
    }

    public Kind kind() {
        return kind;
    }

    public boolean isImage() {
        return kind == Kind.IMAGE;
    }
}
